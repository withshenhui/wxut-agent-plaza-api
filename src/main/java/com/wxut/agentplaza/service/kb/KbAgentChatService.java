package com.wxut.agentplaza.service.kb;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.AgentChatLog;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.AgentChatLogMapper;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.form.FormLlmService;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Native RAG agent chat: retrieve (auto-bound dept KB + manual kb_ids) -> prompt
 * with [n] citations -> stream answer + citation event.
 */
@Service
public class KbAgentChatService {

    private final AgentMapper agentMapper;
    private final KbMapper kbMapper;
    private final SysUserMapper userMapper;
    private final KbSearchService searchService;
    private final FormLlmService llm;
    private final PermissionService permissionService;
    private final AgentChatLogMapper chatLogMapper;
    private final com.wxut.agentplaza.service.quota.QuotaService quotaService;

    public KbAgentChatService(AgentMapper agentMapper, KbMapper kbMapper, SysUserMapper userMapper,
                              KbSearchService searchService, FormLlmService llm,
                              PermissionService permissionService, AgentChatLogMapper chatLogMapper,
                              com.wxut.agentplaza.service.quota.QuotaService quotaService) {
        this.agentMapper = agentMapper; this.kbMapper = kbMapper;
        this.userMapper = userMapper; this.searchService = searchService;
        this.llm = llm;
        this.permissionService = permissionService;
        this.chatLogMapper = chatLogMapper;
        this.quotaService = quotaService;
    }

    public static class Citation {
        public int no;
        public String type, doc, loc, q, a, txt;
    }

    public void chat(Long agentId, String q, Long userId, SseEmitter emitter) {
        long t0 = System.currentTimeMillis();
        try {
            Agent agent = agentMapper.selectById(agentId);
            if (agent == null || !"native-rag".equals(agent.getAgentType())) {
                emitter.send(SseEmitter.event().name("error").data("{\"message\":\"not a native-rag agent\"}"));
                emitter.complete();
                return;
            }

            boolean userAgent = agent.getOwnerUserId() != null;
            SysUser asker = userId == null ? null : userMapper.selectById(userId);
            boolean manage = userId != null && permissionService.has(userId, "kb.manage");
            if (userAgent) {
                boolean published = "published".equals(agent.getPublishStatus());
                boolean owner = userId != null && userId.equals(agent.getOwnerUserId());
                if (asker == null) {
                    sendChatError(emitter, "请先登录后使用该智能体");
                    return;
                }
                if (!published && !owner) {
                    sendChatError(emitter, "该智能体尚未公开，暂不可用");
                    return;
                }
                if (agent.getStatus() != null && agent.getStatus() == 0 && !owner) {
                    sendChatError(emitter, "该智能体已下架");
                    return;
                }
                // 开放范围=仅本学院：非创建者须与生效学院一致才可使用
                if (published && !owner && "college".equals(agent.getScopeType())) {
                    Integer askerCollege = asker.getCollegeId();
                    Integer scopedCollege = agent.getScopeCollegeId();
                    if (askerCollege == null || scopedCollege == null || !scopedCollege.equals(askerCollege)) {
                        sendChatError(emitter, "该智能体仅面向本学院开放，你当前不在开放范围内");
                        return;
                    }
                }
            }

            // 每日 token 配额预检（enabled=false 只记账不拦截；配额故障 fail-open）
            quotaService.assertNotExhausted(userId, asker == null ? null : asker.getRole());

            // resolve KBs
            List<Long> bound = new ArrayList<Long>();
            if (agent.getKbIds() != null && !agent.getKbIds().trim().isEmpty()) {
                for (String s : agent.getKbIds().split(",")) {
                    try { bound.add(Long.parseLong(s.trim())); } catch (Exception ignore) {}
                }
            }
            List<Long> kbIds = new ArrayList<Long>();
            if (userAgent) {
                // 用户自建：仅检索勾选的知识库。未上架时按提问人可读范围过滤；
                // 上架经管理员审核通过后，绑定的个人库/部门库随智能体开放检索（否则他人无法使用该智能体）
                boolean published = "published".equals(agent.getPublishStatus());
                for (Long kid : bound) {
                    Kb kb = kbMapper.selectById(kid);
                    if (readableBy(kb, asker, manage)
                            || (published && KbBindingSupport.isPersonalBindable(kb))) {
                        kbIds.add(kid);
                    }
                }
            } else {
                // 官方智能体：保留原有自动并入规则（绑定库 + 提问人本部门库 + is_shared 公共库），但补齐可读性过滤
                for (Long kid : bound) {
                    Kb kb = kbMapper.selectById(kid);
                    if (readableBy(kb, asker, manage)) kbIds.add(kid);
                }
                if (asker != null && asker.getCollegeId() != null) {
                    for (Kb kb : kbMapper.selectList(new QueryWrapper<Kb>()
                            .eq("visibility", "dept").eq("dept_id", asker.getCollegeId()).eq("status", "ok"))) {
                        if (!kbIds.contains(kb.getId())) kbIds.add(kb.getId());
                    }
                }
                // 公共知识库（is_shared）：学校简介等公共内容对所有智能体生效，自动并入检索范围
                for (Kb kb : kbMapper.selectList(new QueryWrapper<Kb>().eq("is_shared", 1))) {
                    if (!kbIds.contains(kb.getId()) && readableBy(kb, asker, manage)) kbIds.add(kb.getId());
                }
            }
            if (kbIds.isEmpty()) {
                emitter.send(SseEmitter.event().name("error").data("{\"message\":\"该智能体未绑定知识库\"}"));
                emitter.complete();
                return;
            }

            // 寒暄/闲聊判断：纯规则（LLM 分类一次往返 10s+ 拖慢首字，弃用；未命中按知识问题处理最坏只是多查一次库）
            String agentName = agent.getName() == null ? "制度助手" : agent.getName();
            if (isChitchatFast(q)) {
                emitter.send(SseEmitter.event().name("tool")
                        .data("{\"message\":\"思考中…\"}"));
                String casual = casualReply(agentName, agent.getDescription(), q, llm, userId);
                if (casual != null && !casual.trim().isEmpty()) {
                    for (String piece : casual.split("(?<=。|！|？|\\n)")) {
                        if (piece.trim().isEmpty()) continue;
                        emitter.send(SseEmitter.event().name("text")
                                .data("{\"data\":" + new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(piece) + "}"));
                    }
                    int casualFirstTokenMs = (int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - t0);
                    logChat(agentId, userId, q, 0, 0, casual.length(), t0, casualFirstTokenMs, "chitchat", 0);
                    emitter.send(SseEmitter.event().name("done").data("{}"));
                    emitter.complete();
                    return;
                }
            }

            emitter.send(SseEmitter.event().name("tool")
                    .data("{\"message\":\"正在检索知识库…\"}"));

            List<Long> searchKbIds = searchService.routeKbIds(kbIds, q);
            List<KbSearchService.Hit> hits = searchService.search(searchKbIds, q, 5);
            if (hits.isEmpty() && !searchKbIds.equals(kbIds)) {
                hits = searchService.search(kbIds, q, 5);
            }
            // 引用编号与正文 [n] 一一对应：**每个命中片段各占一个编号，不做按文档去重合并**。
            // 旧逻辑按 doc 合并同文档片段，导致 context 里的 [n] 数量少于模型实际会列举的要点，
            // 模型据此写出 [1][2][3] 而 citations 只有 [1]——正文出现无引用卡的编号（点 [2] 无反应）。
            // 现在 no = 1..N 严格等于 context 中给出的锚点数，同文档不同片段各留一条（no 唯一、内容可相同）。
            List<Citation> citations = new ArrayList<Citation>();
            for (KbSearchService.Hit h : hits) {
                Citation c = new Citation();
                c.no = citations.size() + 1;
                c.type = h.type; c.doc = h.doc; c.loc = h.loc;
                c.q = h.q; c.a = h.a; c.txt = h.txt;
                citations.add(c);
            }
            StringBuilder ctx = new StringBuilder();
            for (Citation c : citations) {
                String body = "qa".equals(c.type) ? ("问：" + c.q + "\n答：" + c.a) : c.txt;
                ctx.append('[').append(c.no).append("] ").append(body == null ? "" : body).append("\n\n");
            }

            String guard = "仅依据下面给出的参考资料回答；回答中用 [编号] 标注每处依据；资料不足以回答时如实说明，不要编造。";
            String system;
            if (userAgent) {
                String custom = agent.getSystemPrompt() == null ? "" : agent.getSystemPrompt().trim();
                if (custom.isEmpty()) {
                    system = "你是\"" + agent.getName() + "\"，无锡职业技术大学的智能问答助手。"
                            + guard + "资料不足时建议咨询相关部门。";
                } else {
                    // 自定义提示词可定义角色与风格，但检索依据与引用底线由平台强制追加，不可覆盖
                    system = custom + "\n\n" + guard;
                }
            } else {
                system = "你是\"" + agent.getName() + "\"，无锡职业技术大学的制度问答智能体。仅依据下面给出的参考资料回答；"
                        + "回答中用 [编号] 标注每处依据；资料不足以回答时如实说明并建议咨询主管部门。"
                        + "涉及办理流程按\"条件→材料→流程→部门\"组织回答。";
            }
            String user = "参考资料：\n" + ctx + "\n问题：" + q;

            // citation event before streaming (frontend renders reference blocks)
            StringBuilder cb = new StringBuilder("[");
            for (int i = 0; i < citations.size(); i++) {
                Citation c = citations.get(i);
                if (i > 0) cb.append(',');
                cb.append("{\"no\":").append(c.no).append(",\"type\":\"").append(c.type)
                        .append("\",\"doc\":\"").append(esc(c.doc)).append("\",\"loc\":\"").append(esc(c.loc))
                        .append("\",\"q\":\"").append(esc(c.q)).append("\",\"a\":\"").append(esc(c.a))
                        .append("\",\"txt\":\"").append(esc(c.txt == null ? "" :
                                (c.txt.length() > 600 ? c.txt.substring(0, 600) : c.txt))).append("\"}");
            }
            cb.append(']');
            emitter.send(SseEmitter.event().name("citation").data(cb.toString()));

            final SseEmitter em = emitter;
            final long[] firstTokenAt = {0L};
            String answer;
            try {
                answer = llm.chatStream(system, user, new java.util.function.Consumer<String>() {
                    public void accept(String delta) {
                        if (firstTokenAt[0] == 0L) firstTokenAt[0] = System.currentTimeMillis();
                        try {
                            em.send(SseEmitter.event().name("text").data(
                                    "{\"data\":" + new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(delta) + "}"));
                        } catch (Exception ignore) {}
                    }
                }, userId);
            } catch (Exception streamErr) {
                // LLM 失败也要落一条错误日志（不计入未命中，仅计入质量总览的错误量）
                logChat(agentId, userId, q, hits.size(), citations.size(), 0, t0, null, "error", 0);
                throw streamErr;
            }
            // 质量中心：落问答日志并把 logId 通过 meta 事件下发（前端据此提交“有帮助/没帮助”反馈）
            int answerChars = answer == null ? 0 : answer.length();
            boolean miss = citations.isEmpty() || hits.isEmpty();
            String status = miss ? "no_hit" : "ok";
            Integer firstTokenMs = firstTokenAt[0] > 0L
                    ? (int) Math.min(Integer.MAX_VALUE, firstTokenAt[0] - t0) : null;
            Long logId = logChat(agentId, userId, q, hits.size(), citations.size(), answerChars, t0, firstTokenMs, status, miss ? 1 : 0);
            if (logId != null) {
                try {
                    emitter.send(SseEmitter.event().name("meta").data("{\"logId\":" + logId + "}"));
                } catch (Exception ignore) {}
            }
            emitter.send(SseEmitter.event().name("done").data("{}"));
            emitter.complete();
        } catch (Exception e) {
            // 上下文超长：不抛原始异常，发结构化 error 事件（code=context_exceeded），前端渲染友好提示卡
            boolean ctxExceeded = e instanceof com.wxut.agentplaza.exception.ContextExceededException;
            boolean quotaExceeded = e instanceof com.wxut.agentplaza.exception.QuotaExceededException;
            try {
                emitter.send(SseEmitter.event().name("error").data(ctxExceeded
                        ? com.wxut.agentplaza.exception.ContextExceededException.sseData()
                        : quotaExceeded
                            ? com.wxut.agentplaza.exception.QuotaExceededException.sseData()
                            : "{\"message\":\"" + esc(e.getMessage()) + "\"}"));
            } catch (Exception ignore) {}
            if (ctxExceeded || quotaExceeded) {
                emitter.complete();
            } else {
                emitter.completeWithError(e);
            }
        }
    }

    /** 落一条问答质量日志（失败不影响对话主流程）；返回日志 id 供前端反馈绑定。 */
    private Long logChat(Long agentId, Long userId, String q, int hits, int citations, int answerChars,
                         long t0, Integer firstTokenMs, String status, int miss) {
        try {
            AgentChatLog row = new AgentChatLog();
            row.setAgentId(agentId);
            row.setUserId(userId);
            String question = q == null ? "" : q.trim();
            row.setQuestion(question.length() > 1000 ? question.substring(0, 1000) : question);
            row.setHitCount(hits);
            row.setCitationCount(citations);
            row.setAnswerChars(answerChars);
            row.setLatencyMs((int) Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - t0));
            row.setFirstTokenMs(firstTokenMs);
            row.setStatus(status);
            row.setMiss(miss);
            row.setHandled(0);
            row.setCreatedAt(LocalDateTime.now());
            chatLogMapper.insert(row);
            return row.getId();
        } catch (Exception e) {
            System.err.println("[chat-log] insert failed: " + e.getMessage());
            return null;
        }
    }

    /** 提问人是否可读该知识库：公开且已审核、本人私有、本部门（或 kb.manage）、他人私有拒绝。 */
    private static boolean readableBy(Kb kb, SysUser asker, boolean manage) {
        if (kb == null) return false;
        boolean owner = asker != null && kb.getOwnerUserId() != null && kb.getOwnerUserId().equals(asker.getId());
        if (owner) return true;
        if ("public".equals(kb.getVisibility())) {
            return "ok".equals(kb.getStatus());
        }
        if ("dept".equals(kb.getVisibility())) {
            if (!"ok".equals(kb.getStatus())) return false;
            return manage || (asker != null && kb.getDeptId() != null && kb.getDeptId().equals(asker.getCollegeId()));
        }
        return false;
    }

    private static void sendChatError(SseEmitter emitter, String msg) {
        try {
            emitter.send(SseEmitter.event().name("error")
                    .data("{\"message\":\"" + esc(msg) + "\"}"));
            emitter.complete();
        } catch (Exception ignore) {}
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    /**
     * 规则快速短路：命中寒暄模式（你好/在吗/你是谁/能干什么/谢谢等）直接判定，
     * 免去 LLM 分类的秒级延迟。短消息（<=6 字）更宽松——长句几乎必是知识问题。
     */
    private static boolean isChitchatFast(String q) {
        if (q == null) return true;
        String s = q.trim();
        if (s.isEmpty()) return true;
        if (s.length() > 30) return false;
        String low = s.toLowerCase();
        if (s.length() <= 6) {
            // 极短消息：含问号/数字多半是查询，纯问候词直接放行
            if (s.matches(".*[\\d?？].*")) return false;
            return s.contains("你好") || s.contains("您好") || low.contains("hi")
                    || low.contains("hello") || s.contains("在吗") || s.contains("在么")
                    || s.contains("嗨") || s.contains("哈喽") || s.equals("你是谁")
                    || s.contains("谢谢") || s.contains("感谢") || s.contains("再见")
                    || s.contains("拜拜");
        }
        // 中等长度：身份/能力/寒暄关键词（"怎么"开头的办理类问题不算寒暄）
        boolean chitchatWord = low.contains("你是谁") || low.contains("你叫什么") || low.contains("你是什么")
                || low.contains("自我介绍") || low.contains("你能干什么") || low.contains("你能做什么")
                || low.contains("你会做什么") || low.contains("你有什么功能") || low.contains("你可以做什么")
                || low.contains("你有什么本事") || low.contains("怎么使用") || low.contains("怎么用你")
                || (low.contains("你") && low.contains("是谁"))
                || low.matches("^(你好|您好|哈喽|嗨|hi|hello|在吗|在么)[,，。!！~～\\s].*");
        boolean knowledgeHint = low.contains("流程") || low.contains("规定") || low.contains("条件")
                || low.contains("怎么办") || low.contains("怎么办理") || low.contains("有哪些") || low.contains("要求");
        return chitchatWord && !knowledgeHint;
    }

    /** 寒暄模式下以智能体身份直接回答（不查知识库） */
    private String casualReply(String agentName, String agentDesc, String q, FormLlmService llm, Long userId) {
        try {
            String sys = "你是\"" + agentName + "\"，无锡职业技术大学的校园智能体"
                    + (agentDesc != null && !agentDesc.isEmpty() ? "（职能：" + agentDesc + "）" : "")
                    + "。用户正在和你寒暄或询问你的身份/能力。请自然、简短地回应："
                    + "先介绍自己是谁（报出名字和职能），再根据用户的话回应；"
                    + "可以提一句你擅长回答学校制度与办事流程问题且答案带原文出处；"
                    + "不要编造具体制度内容（那需要查知识库），不要长篇大论，控制在 3 句话内。";
            return llm.chat(sys, q, userId);
        } catch (Exception e) {
            return null;
        }
    }
}
