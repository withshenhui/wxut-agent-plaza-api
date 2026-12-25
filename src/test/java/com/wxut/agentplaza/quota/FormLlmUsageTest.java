package com.wxut.agentplaza.quota;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.mapper.QuotaUsageMapper;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.form.FormLlmService;
import com.wxut.agentplaza.service.quota.QuotaService;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.net.URLStreamHandlerFactory;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FormLlmUsageTest {

    private final ObjectMapper om = new ObjectMapper();

    // ---- 流式 IO 异常路径测试基建：自定义 URL 协议 stub（不起 HTTP 服务、不引入新依赖） ----

    /** 包内可见：FormFillQuotaTest 复用同一 llmtest:// stub 基建（factory 每 JVM 仅一份，surefire 顺序执行）。 */
    static volatile HttpURLConnection stubConn;

    static {
        try {
            URL.setURLStreamHandlerFactory(new URLStreamHandlerFactory() {
                @Override public URLStreamHandler createURLStreamHandler(String protocol) {
                    if (!"llmtest".equals(protocol)) return null; // 其余协议走 JDK 默认
                    return new URLStreamHandler() {
                        @Override protected URLConnection openConnection(URL u) { return stubConn; }
                    };
                }
            });
        } catch (Error ignore) {
            // factory 每 JVM 只允许设置一次；已被其他测试设置时不覆盖
        }
    }

    private static SysConfig cfgVal(String v) {
        SysConfig s = new SysConfig();
        s.setConfigValue(v);
        return s;
    }

    private FormLlmService newSvc(QuotaService quota) {
        SysConfigService cfg = mock(SysConfigService.class);
        when(cfg.getByKey("llm.base_url")).thenReturn(cfgVal("llmtest://local"));
        when(cfg.getByKey("llm.api_key")).thenReturn(cfgVal(""));
        when(cfg.getByKey("llm.model")).thenReturn(cfgVal("m"));
        return new FormLlmService(cfg, quota);
    }

    /** SSE 载荷读完后：failAtEnd=true 抛 IOException 模拟上游断流，否则正常 EOF。包内可见供 FormFillQuotaTest 复用。 */
    static InputStream sse(final String payload, final boolean failAtEnd) {
        final byte[] data = payload.getBytes(StandardCharsets.UTF_8);
        return new InputStream() {
            int pos = 0;
            @Override public int read() throws IOException {
                if (pos < data.length) return data[pos++] & 0xff;
                if (failAtEnd) throw new IOException("simulated upstream disconnect");
                return -1;
            }
            @Override public int read(byte[] b, int off, int len) throws IOException {
                if (pos < data.length) {
                    int n = Math.min(len, data.length - pos);
                    System.arraycopy(data, pos, b, off, n);
                    pos += n;
                    return n;
                }
                if (failAtEnd) throw new IOException("simulated upstream disconnect");
                return -1;
            }
        };
    }

    private static void stubHttp(String payload, boolean failAtEnd) throws Exception {
        HttpURLConnection conn = mock(HttpURLConnection.class);
        when(conn.getOutputStream()).thenReturn(new ByteArrayOutputStream());
        when(conn.getResponseCode()).thenReturn(200);
        when(conn.getInputStream()).thenReturn(sse(payload, failAtEnd));
        stubConn = conn;
    }

    private static final String DELTA_CHUNK = "data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\n";
    private static final String USAGE_CHUNK = "data: {\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":80}}\n\n";

    private FormLlmService newSvc() {
        return new FormLlmService(mock(SysConfigService.class),
                new QuotaService(mock(SysConfigService.class), mock(QuotaUsageMapper.class)));
    }

    @Test
    void estTokensCharsTimes1Point2() {
        assertEquals(4, FormLlmService.estTokens("abc"));   // 3*1.2=3.6 → 4
        assertEquals(0, FormLlmService.estTokens(null));
        assertEquals(0, FormLlmService.estTokens(""));
        assertEquals(12, FormLlmService.estTokens("0123456789")); // 10*1.2
    }

    @Test
    void usageOfReadsFinalChunk() throws Exception {
        ObjectNode evt = om.createObjectNode();
        ObjectNode u = evt.putObject("usage");
        u.put("prompt_tokens", 120);
        u.put("completion_tokens", 80);
        long[] got = FormLlmService.usageOf(om.readTree(om.writeValueAsString(evt)));
        assertNotNull(got);
        assertEquals(120, got[0]);
        assertEquals(80, got[1]);
    }

    @Test
    void usageOfNullForDeltaChunk() throws Exception {
        assertNull(FormLlmService.usageOf(om.readTree("{\"choices\":[{\"delta\":{\"content\":\"x\"}}]}")));
    }

    @Test
    void streamBodyHasIncludeUsage() {
        ObjectNode body = newSvc().buildBody("m", true, "s", "u");
        assertTrue(body.path("stream_options").path("include_usage").asBoolean());
    }

    @Test
    void nonStreamBodyHasNoStreamOptions() {
        ObjectNode body = newSvc().buildBody("m", false, "s", "u");
        assertTrue(body.path("stream_options").isMissingNode());
    }

    // ---- spec §5.3：流读中途 IO 异常但已捕获 usage → 先记账再原样上抛 ----

    @Test
    void streamIoErrorAfterUsageStillRecords() throws Exception {
        stubHttp(DELTA_CHUNK + USAGE_CHUNK, true);
        QuotaService quota = mock(QuotaService.class);
        FormLlmService svc = newSvc(quota);
        IOException ex = assertThrows(IOException.class,
                () -> svc.chatStream("s", "u", piece -> { }, 42L));
        assertEquals("simulated upstream disconnect", ex.getMessage()); // 原样 rethrow，未被包装/吞掉
        verify(quota, times(1)).record(42L, 120L, 80L);
    }

    @Test
    void dualCallbackStreamIoErrorAfterUsageStillRecords() throws Exception {
        stubHttp(DELTA_CHUNK + USAGE_CHUNK, true);
        QuotaService quota = mock(QuotaService.class);
        FormLlmService svc = newSvc(quota);
        IOException ex = assertThrows(IOException.class,
                () -> svc.chatStream("s", "u", reason -> { }, piece -> { }, 42L));
        assertEquals("simulated upstream disconnect", ex.getMessage());
        verify(quota, times(1)).record(42L, 120L, 80L);
    }

    @Test
    void streamIoErrorWithoutUsageDoesNotRecord() throws Exception {
        stubHttp(DELTA_CHUNK, true); // 未收到 usage chunk 即断流 → 不记账（按 finding 口径）
        QuotaService quota = mock(QuotaService.class);
        FormLlmService svc = newSvc(quota);
        assertThrows(IOException.class, () -> svc.chatStream("s", "u", piece -> { }, 42L));
        verifyNoInteractions(quota);
    }

    @Test
    void streamSuccessRecordsExactlyOnce() throws Exception {
        stubHttp(DELTA_CHUNK + USAGE_CHUNK + "data: [DONE]\n\n", false);
        QuotaService quota = mock(QuotaService.class);
        FormLlmService svc = newSvc(quota);
        String text = svc.chatStream("s", "u", piece -> { }, 42L);
        assertEquals("hi", text);
        verify(quota, times(1)).record(42L, 120L, 80L); // 成功路径不得双记
    }

    @Test
    void dualCallbackStreamSuccessRecordsExactlyOnce() throws Exception {
        stubHttp(DELTA_CHUNK + USAGE_CHUNK + "data: [DONE]\n\n", false);
        QuotaService quota = mock(QuotaService.class);
        FormLlmService svc = newSvc(quota);
        String text = svc.chatStream("s", "u", reason -> { }, piece -> { }, 42L);
        assertEquals("hi", text);
        verify(quota, times(1)).record(42L, 120L, 80L);
    }
}
