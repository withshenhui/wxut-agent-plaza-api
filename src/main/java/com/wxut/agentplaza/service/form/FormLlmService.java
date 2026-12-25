package com.wxut.agentplaza.service.form;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.wxut.agentplaza.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 智能填报-大模型访问（OpenAI 兼容协议）。
 * 配置来源 sys_config：llm.base_url / llm.api_key / llm.model（与查询网关共用一套配置，
 * 可在管理后台"大模型配置"在线切换并即时生效）。
 *
 * <p>HTTP 用 JDK8 原生 {@link HttpURLConnection} 实现（不依赖 java.net.http，保证线上 JDK8 可运行）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FormLlmService {

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int CHAT_READ_TIMEOUT_MS = 60000;
    private static final int STREAM_READ_TIMEOUT_MS = 180000;

    private final SysConfigService configService;
    private final com.wxut.agentplaza.service.quota.QuotaService quotaService;
    private final ObjectMapper om = new ObjectMapper();

    public static class Cfg {
        public final String baseUrl, apiKey, model;
        Cfg(String baseUrl, String apiKey, String model) {
            this.baseUrl = baseUrl; this.apiKey = apiKey; this.model = model;
        }
        public boolean ready() {
            return baseUrl != null && !baseUrl.isEmpty() && model != null && !model.isEmpty();
        }
    }

    public Cfg cfg() {
        String base = "", key = "", model = "";
        try { base = nz(configService.getByKey("llm.base_url").getConfigValue()); } catch (Exception ignore) {}
        try { key = nz(configService.getByKey("llm.api_key").getConfigValue()); } catch (Exception ignore) {}
        try { model = nz(configService.getByKey("llm.model").getConfigValue()); } catch (Exception ignore) {}
        return new Cfg(base.replaceAll("/+$", ""), key, model);
    }

    private static String nz(String s) { return s == null ? "" : s.trim(); }

    /** 上游不回 usage 时的兜底估算：字符数 × 1.2（与前端 ctxLimit 同口径）。 */
    public static long estTokens(String s) {
        return s == null ? 0 : Math.round(s.length() * 1.2);
    }

    /** 流式末尾 usage chunk（choices 可空）；无 usage 返回 null。 */
    public static long[] usageOf(com.fasterxml.jackson.databind.JsonNode evt) {
        JsonNode u = evt.path("usage");
        if (u.hasNonNull("prompt_tokens") || u.hasNonNull("completion_tokens")) {
            return new long[]{ u.path("prompt_tokens").asLong(0), u.path("completion_tokens").asLong(0) };
        }
        return null;
    }

    /** 流式记账统一口径：usage 缺失时估算兜底后 record；成功/中途异常两路径共用。record 自身吞异常，不影响原异常传播。 */
    private void recordStreamUsage(Long userId, long[] usage, String systemPrompt, String userPrompt, String fullText) {
        long p = usage[0], cc = usage[1];
        if (p == 0 && cc == 0) {
            p = estTokens(systemPrompt) + estTokens(userPrompt);
            cc = estTokens(fullText);
        }
        quotaService.record(resolveUserId(userId), p, cc);
    }

    /** 显式 userId 优先（异步线程必须显式传）；否则尝试 SecurityContext；系统任务取不到 → null 不记账。 */
    private Long resolveUserId(Long explicit) {
        if (explicit != null) return explicit;
        try {
            org.springframework.security.core.Authentication a =
                    org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
            if (a != null && a.getPrincipal() instanceof Long) return (Long) a.getPrincipal();
        } catch (Exception ignore) {}
        return null;
    }

    /** 非流式对话：返回完整文本。失败抛异常，由调用方兜底。 */
    public String chat(String systemPrompt, String userPrompt) throws Exception {
        return chat(systemPrompt, userPrompt, null);
    }

    /** 带 userId 重载：答完记账（enabled=false 也记；只记账不预检）。 */
    public String chat(String systemPrompt, String userPrompt, Long userId) throws Exception {
        Cfg c = cfg();
        if (!c.ready()) throw new IllegalStateException("大模型未配置（sys_config llm.*）");
        ObjectNode body = buildBody(c.model, false, systemPrompt, userPrompt);

        HttpURLConnection conn = open(c, c.baseUrl + "/chat/completions", CHAT_READ_TIMEOUT_MS);
        try {
            write(conn, om.writeValueAsString(body));
            int status = conn.getResponseCode();
            String respText = readAll(status >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (status != 200) throw httpError(status, respText);
            JsonNode root = om.readTree(respText);
            JsonNode content = root.path("choices").path(0).path("message").path("content");
            if (content.isMissingNode()) throw new IllegalStateException("LLM 返回缺少 content");
            String text = content.asText("");
            long p = root.path("usage").path("prompt_tokens").asLong(0);
            long cc = root.path("usage").path("completion_tokens").asLong(0);
            if (p == 0 && cc == 0) {
                p = estTokens(systemPrompt) + estTokens(userPrompt);
                cc = estTokens(text);
            }
            quotaService.record(resolveUserId(userId), p, cc);
            return text;
        } finally {
            conn.disconnect();
        }
    }

    /**
     * 流式对话：每收到一个增量片段回调 onDelta。返回拼接的完整文本。
     * 失败抛异常，由调用方兜底。
     */
    public String chatStream(String systemPrompt, String userPrompt, java.util.function.Consumer<String> onDelta) throws Exception {
        return chatStream(systemPrompt, userPrompt, onDelta, (Long) null);
    }

    public String chatStream(String systemPrompt, String userPrompt, java.util.function.Consumer<String> onDelta, Long userId) throws Exception {
        Cfg c = cfg();
        if (!c.ready()) throw new IllegalStateException("大模型未配置（sys_config llm.*）");
        ObjectNode body = buildBody(c.model, true, systemPrompt, userPrompt);

        HttpURLConnection conn = open(c, c.baseUrl + "/chat/completions", STREAM_READ_TIMEOUT_MS);
        conn.setRequestProperty("Accept", "text/event-stream");
        try {
            write(conn, om.writeValueAsString(body));
            int status = conn.getResponseCode();
            if (status != 200) {
                throw httpError(status, readAll(conn.getErrorStream()));
            }
            StringBuilder full = new StringBuilder();
            final long[] usage = new long[2];
            try {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (!line.startsWith("data:")) continue;
                        String data = line.substring(5).trim();
                        if (data.isEmpty() || "[DONE]".equals(data)) continue;
                        try {
                            JsonNode evt = om.readTree(data);
                            long[] u = usageOf(evt);
                            if (u != null) { usage[0] = u[0]; usage[1] = u[1]; }
                            JsonNode delta = evt.path("choices").path(0).path("delta").path("content");
                            if (delta.isMissingNode()) continue;
                            String piece = delta.asText("");
                            if (!piece.isEmpty()) {
                                full.append(piece);
                                onDelta.accept(piece);
                            }
                        } catch (Exception ignore) {
                            // 单个分片解析失败不影响后续流
                        }
                    }
                }
            } catch (Exception e) {
                // spec §5.3：中途断流/读超时但已捕获 usage → 先记账再原样上抛（上游已消耗 tokens 不漏记）
                if (usage[0] + usage[1] > 0) {
                    recordStreamUsage(userId, usage, systemPrompt, userPrompt, full.toString());
                }
                throw e;
            }
            recordStreamUsage(userId, usage, systemPrompt, userPrompt, full.toString());
            if (full.length() == 0) throw new IllegalStateException("LLM 流式返回为空");
            return full.toString();
        } finally {
            conn.disconnect();
        }
    }

    /** 双回调流式：onReasoning 收推理模型思考增量，onDelta 收正文增量 */
    public String chatStream(String systemPrompt, String userPrompt,
            java.util.function.Consumer<String> onReasoning, java.util.function.Consumer<String> onDelta) throws Exception {
        return chatStream(systemPrompt, userPrompt, onReasoning, onDelta, null);
    }

    public String chatStream(String systemPrompt, String userPrompt,
            java.util.function.Consumer<String> onReasoning, java.util.function.Consumer<String> onDelta, Long userId) throws Exception {
        Cfg c = cfg();
        if (!c.ready()) throw new IllegalStateException("大模型未配置（sys_config llm.*）");
        ObjectNode body = buildBody(c.model, true, systemPrompt, userPrompt);
        HttpURLConnection conn = open(c, c.baseUrl + "/chat/completions", STREAM_READ_TIMEOUT_MS);
        conn.setRequestProperty("Accept", "text/event-stream");
        try {
            write(conn, om.writeValueAsString(body));
            int status = conn.getResponseCode();
            if (status != 200) {
                throw httpError(status, readAll(conn.getErrorStream()));
            }
            StringBuilder full = new StringBuilder();
            final long[] usage = new long[2];
            try {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (!line.startsWith("data:")) continue;
                        String data = line.substring(5).trim();
                        if (data.isEmpty() || "[DONE]".equals(data)) continue;
                        try {
                            JsonNode evt = om.readTree(data);
                            long[] u = usageOf(evt);
                            if (u != null) { usage[0] = u[0]; usage[1] = u[1]; }
                            JsonNode choice = evt.path("choices").path(0).path("delta");
                            String reason = choice.path("reasoning_content").asText("");
                            if (!reason.isEmpty() && onReasoning != null) onReasoning.accept(reason);
                            String piece = choice.path("content").asText("");
                            if (!piece.isEmpty()) {
                                full.append(piece);
                                if (onDelta != null) onDelta.accept(piece);
                            }
                        } catch (Exception ignore) {
                            // 单个分片解析失败不影响后续流
                        }
                    }
                }
            } catch (Exception e) {
                // spec §5.3：中途断流/读超时但已捕获 usage → 先记账再原样上抛（上游已消耗 tokens 不漏记）
                if (usage[0] + usage[1] > 0) {
                    recordStreamUsage(userId, usage, systemPrompt, userPrompt, full.toString());
                }
                throw e;
            }
            recordStreamUsage(userId, usage, systemPrompt, userPrompt, full.toString());
            if (full.length() == 0) throw new IllegalStateException("LLM 流式返回为空");
            return full.toString();
        } finally {
            conn.disconnect();
        }
    }

    public ObjectNode buildBody(String model, boolean stream, String systemPrompt, String userPrompt) {
        ObjectNode body = om.createObjectNode();
        body.put("model", model);
        body.put("stream", stream);
        if (stream) {
            // 让上游在流末尾回 usage chunk（OpenAI 兼容协议；不回则估算兜底）
            ObjectNode so = body.putObject("stream_options");
            so.put("include_usage", true);
        }
        ArrayNode msgs = body.putArray("messages");
        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            ObjectNode m = msgs.addObject(); m.put("role", "system"); m.put("content", systemPrompt);
        }
        ObjectNode u = msgs.addObject(); u.put("role", "user"); u.put("content", userPrompt);
        return body;
    }

    private static HttpURLConnection open(Cfg c, String url, int readTimeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(readTimeoutMs);
        conn.setDoOutput(true);
        // SSE 场景必须禁用压缩/缓冲，否则分片会被攒到最后一次性到达
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept-Encoding", "identity");
        if (c.apiKey != null && !c.apiKey.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + c.apiKey);
        }
        return conn;
    }

    private static void write(HttpURLConnection conn, String json) throws Exception {
        try (OutputStream os = conn.getOutputStream()) {
            os.write(json.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String trunc(String s) {
        if (s == null) return "";
        return s.length() > 200 ? s.substring(0, 200) : s;
    }

    /**
     * 非 200 的统一错误映射：上游 400 且响应体提示"上下文超长"时，转成业务异常
     * {@link com.wxut.agentplaza.exception.ContextExceededException}（code=context_exceeded + 友好文案），
     * 不再把原始 HTTP 报错抛给上层/用户；其余错误仍按原样上抛，由各调用方兜底。
     */
    private static RuntimeException httpError(int status, String respText) {
        if (isContextExceeded(status, respText)) return new com.wxut.agentplaza.exception.ContextExceededException();
        return new IllegalStateException("LLM HTTP " + status + ": " + trunc(respText));
    }

    /** HTTP 400 且响应体含 "maximum context length"/"context length" → 判定本次内容超出可处理范围。 */
    public static boolean isContextExceeded(int status, String respText) {
        if (status != 400 || respText == null) return false;
        String low = respText.toLowerCase(java.util.Locale.ROOT);
        return low.contains("maximum context length") || low.contains("context length");
    }
}
