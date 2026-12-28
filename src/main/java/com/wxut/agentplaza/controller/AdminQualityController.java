package com.wxut.agentplaza.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.AgentChatLog;
import com.wxut.agentplaza.entity.AgentKbSuggestion;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.mapper.AgentChatLogMapper;
import com.wxut.agentplaza.mapper.AgentKbSuggestionMapper;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.service.form.FormLlmService;
import com.wxut.agentplaza.service.kb.KbSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能体运营与质量中心（管理后台）：
 * 一、运营看板：分智能体统计问答量 / 未命中率 / 引用率 / 首答耗时 / 满意度 / 访问量；
 * 二、未命中问题 TOP：无检索依据的问题聚合，一键转「知识库补充任务」；
 * 三、补充任务：人工补充答案（可 AI 依据现有知识库起草）→ 采纳 / 忽略，形成质量闭环。
 */
@Tag(name = "智能体运营与质量")
@RestController
@RequestMapping("/api/v1/admin/quality")
@RequiredArgsConstructor
@PreAuthorize("@authz.has('admin.quality')")
public class AdminQualityController {

    private final JdbcTemplate jdbcTemplate;
    private final AgentChatLogMapper chatLogMapper;
    private final AgentKbSuggestionMapper suggestionMapper;
    private final AgentMapper agentMapper;
    private final KbMapper kbMapper;
    private final KbSearchService searchService;
    private final FormLlmService llm;
    private static final ObjectMapper OM = new ObjectMapper();

    private static Timestamp cutoff(int days) {
        int d = days <= 0 ? 30 : Math.min(days, 365);
        return Timestamp.valueOf(LocalDateTime.now().minusDays(d));
    }

    @GetMapping("/overview")
    @Operation(summary = "质量总览 + 智能体运营分页列表")
    public Result<Map<String, Object>> overview(@RequestParam(defaultValue = "30") int days,
                                                @RequestParam(required = false) String q,
                                                @RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "10") int size) {
        Timestamp from = cutoff(days);
        Map<String, Object> summary = new LinkedHashMap<>();
        Map<String, Object> agg = jdbcTemplate.query(
                "SELECT COUNT(*) AS chats,"
                        + " COALESCE(SUM(CASE WHEN miss=1 THEN 1 ELSE 0 END),0) AS misses,"
                        + " COALESCE(SUM(CASE WHEN citation_count>0 THEN 1 ELSE 0 END),0) AS cited,"
                        + " COALESCE(AVG(latency_ms),0) AS avgLatency,"
                        + " AVG(first_token_ms) AS avgFirstToken,"
                        + " COALESCE(AVG(answer_chars),0) AS avgChars,"
                        + " COALESCE(SUM(CASE WHEN feedback=1 THEN 1 ELSE 0 END),0) AS upCount,"
                        + " COALESCE(SUM(CASE WHEN feedback=-1 THEN 1 ELSE 0 END),0) AS downCount,"
                        + " COUNT(DISTINCT agent_id) AS activeAgents"
                        + " FROM agent_chat_log WHERE created_at >= ?",
                new Object[]{from},
                rs -> {
                    if (!rs.next()) return new LinkedHashMap<String, Object>();
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("chats", rs.getLong("chats"));
                    m.put("misses", rs.getLong("misses"));
                    m.put("cited", rs.getLong("cited"));
                    m.put("avgLatency", Math.round(rs.getDouble("avgLatency")));
                    Object avgFirst = rs.getObject("avgFirstToken");
                    m.put("avgFirstToken", avgFirst == null ? null : Math.round(((Number) avgFirst).doubleValue()));
                    m.put("avgChars", Math.round(rs.getDouble("avgChars")));
                    m.put("upCount", rs.getLong("upCount"));
                    m.put("downCount", rs.getLong("downCount"));
                    m.put("activeAgents", rs.getLong("activeAgents"));
                    return m;
                });
        long chats = num(agg.get("chats"));
        long misses = num(agg.get("misses"));
        long up = num(agg.get("upCount"));
        long down = num(agg.get("downCount"));
        summary.put("chats", chats);
        summary.put("misses", misses);
        summary.put("missRate", chats > 0 ? round4((double) misses / chats) : 0);
        summary.put("avgLatency", agg.get("avgLatency") == null ? 0 : agg.get("avgLatency"));
        summary.put("avgFirstToken", agg.get("avgFirstToken"));
        summary.put("avgChars", agg.get("avgChars") == null ? 0 : agg.get("avgChars"));
        summary.put("upCount", up);
        summary.put("downCount", down);
        summary.put("satisfaction", (up + down) > 0 ? round4((double) up / (up + down)) : null);
        summary.put("activeAgents", agg.get("activeAgents") == null ? 0 : agg.get("activeAgents"));
        Long visits = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(visit_count),0) FROM agent WHERE status IS NULL OR status=1", Long.class);
        summary.put("totalVisits", visits == null ? 0 : visits);
        Long pending = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent_kb_suggestion WHERE status='pending'", Long.class);
        summary.put("pendingSuggestions", pending == null ? 0 : pending);
        Map<String, Object> officeAgg = jdbcTemplate.query(
                "SELECT COUNT(*) AS rated,"
                        + " COALESCE(SUM(CASE WHEN feedback=1 THEN 1 ELSE 0 END),0) AS upCount,"
                        + " COALESCE(SUM(CASE WHEN feedback=-1 THEN 1 ELSE 0 END),0) AS downCount,"
                        + " COALESCE(SUM(CASE WHEN feedback=-1 AND feedback_handled=0 THEN 1 ELSE 0 END),0) AS pendingCount"
                        + " FROM office_guide WHERE feedback IS NOT NULL AND created_at >= ?",
                new Object[]{from},
                rs -> {
                    if (!rs.next()) return new LinkedHashMap<String, Object>();
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("rated", rs.getLong("rated"));
                    m.put("upCount", rs.getLong("upCount"));
                    m.put("downCount", rs.getLong("downCount"));
                    m.put("pendingCount", rs.getLong("pendingCount"));
                    return m;
                });
        long oUp = num(officeAgg.get("upCount"));
        long oDown = num(officeAgg.get("downCount"));
        summary.put("officeRated", num(officeAgg.get("rated")));
        summary.put("officeUpCount", oUp);
        summary.put("officeDownCount", oDown);
        summary.put("officePendingFeedback", num(officeAgg.get("pendingCount")));
        summary.put("officeSatisfaction", (oUp + oDown) > 0 ? round4((double) oUp / (oUp + oDown)) : null);

        String kw = q == null ? "" : q.trim();
        String where = kw.isEmpty() ? "" : " WHERE a.name LIKE ?";
        List<Object> countArgs = new ArrayList<>();
        if (!kw.isEmpty()) countArgs.add("%" + kw + "%");
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent a" + where, Long.class, countArgs.toArray());

        int p = Math.max(1, page);
        int s = Math.min(50, Math.max(1, size));
        List<Object> args = new ArrayList<>();
        args.add(from);
        if (!kw.isEmpty()) args.add("%" + kw + "%");
        args.add(s);
        args.add((long) (p - 1) * s);
        List<Map<String, Object>> agents = jdbcTemplate.query(
                "SELECT a.id, a.name, a.agent_type AS agentType, a.publish_status AS publishStatus,"
                        + " a.status, a.owner_user_id AS ownerUserId, COALESCE(a.visit_count,0) AS visitCount,"
                        + " COALESCE(l.chats,0) AS chats, COALESCE(l.misses,0) AS misses, COALESCE(l.cited,0) AS cited,"
                        + " COALESCE(l.avg_latency,0) AS avgLatency, l.avg_first_token AS avgFirstToken,"
                        + " COALESCE(l.avg_chars,0) AS avgChars,"
                        + " COALESCE(l.up_count,0) AS upCount, COALESCE(l.down_count,0) AS downCount,"
                        + " l.last_chat AS lastChatAt"
                        + " FROM agent a LEFT JOIN ("
                        + "   SELECT agent_id, COUNT(*) chats,"
                        + "     SUM(CASE WHEN miss=1 THEN 1 ELSE 0 END) misses,"
                        + "     SUM(CASE WHEN citation_count>0 THEN 1 ELSE 0 END) cited,"
                        + "     AVG(latency_ms) avg_latency, AVG(first_token_ms) avg_first_token, AVG(answer_chars) avg_chars,"
                        + "     SUM(CASE WHEN feedback=1 THEN 1 ELSE 0 END) up_count,"
                        + "     SUM(CASE WHEN feedback=-1 THEN 1 ELSE 0 END) down_count,"
                        + "     MAX(created_at) last_chat"
                        + "   FROM agent_chat_log WHERE created_at >= ? GROUP BY agent_id"
                        + " ) l ON l.agent_id = a.id"
                        + where
                        + " ORDER BY chats DESC, visitCount DESC, a.id ASC LIMIT ? OFFSET ?",
                args.toArray(),
                (rs, rowNum) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    long c = rs.getLong("chats");
                    long mi = rs.getLong("misses");
                    long ci = rs.getLong("cited");
                    m.put("id", rs.getLong("id"));
                    m.put("name", rs.getString("name"));
                    m.put("agentType", rs.getString("agentType"));
                    m.put("publishStatus", rs.getString("publishStatus"));
                    m.put("status", rs.getObject("status"));
                    m.put("ownerUserId", rs.getObject("ownerUserId"));
                    m.put("visitCount", rs.getLong("visitCount"));
                    m.put("chats", c);
                    m.put("misses", mi);
                    m.put("missRate", c > 0 ? round4((double) mi / c) : 0);
                    m.put("citeRate", c > 0 ? round4((double) ci / c) : 0);
                    m.put("avgLatency", Math.round(rs.getDouble("avgLatency")));
                    Object avgFirst = rs.getObject("avgFirstToken");
                    m.put("avgFirstToken", avgFirst == null ? null : Math.round(((Number) avgFirst).doubleValue()));
                    m.put("avgChars", Math.round(rs.getDouble("avgChars")));
                    m.put("upCount", rs.getLong("upCount"));
                    m.put("downCount", rs.getLong("downCount"));
                    Object last = rs.getTimestamp("lastChatAt");
                    m.put("lastChatAt", last == null ? null : String.valueOf(last).replace('T', ' ').substring(0, Math.min(19, String.valueOf(last).length())));
                    return m;
                });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("agents", new PageResult<>(agents, total == null ? 0 : total, p, s));
        out.put("days", days <= 0 ? 30 : Math.min(days, 365));
        return Result.success(out);
    }

    @GetMapping("/top-missed")
    @Operation(summary = "未命中问题 TOP（未转补充任务）")
    public Result<List<Map<String, Object>>> topMissed(@RequestParam(defaultValue = "30") int days,
                                                        @RequestParam(required = false) Long agentId,
                                                        @RequestParam(defaultValue = "10") int limit) {
        Timestamp from = cutoff(days);
        int lim = Math.min(30, Math.max(1, limit));
        StringBuilder sql = new StringBuilder(
                "SELECT l.question, COUNT(*) AS cnt, MAX(l.created_at) AS lastAt,"
                        + " MAX(l.id) AS latestLogId, MAX(l.agent_id) AS latestAgentId,"
                        + " GROUP_CONCAT(DISTINCT l.agent_id) AS agentIds,"
                        + " GROUP_CONCAT(DISTINCT a.name ORDER BY a.name SEPARATOR '、') AS agentNames"
                        + " FROM agent_chat_log l LEFT JOIN agent a ON a.id = l.agent_id"
                        + " WHERE l.miss=1 AND l.handled=0 AND l.created_at >= ?");
        List<Object> args = new ArrayList<>();
        args.add(from);
        if (agentId != null) { sql.append(" AND l.agent_id = ?"); args.add(agentId); }
        sql.append(" GROUP BY l.question ORDER BY cnt DESC, lastAt DESC LIMIT ?");
        args.add(lim);
        List<Map<String, Object>> rows = jdbcTemplate.query(sql.toString(), args.toArray(), (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("question", rs.getString("question"));
            m.put("count", rs.getLong("cnt"));
            Object last = rs.getTimestamp("lastAt");
            m.put("lastAt", last == null ? null : String.valueOf(last).replace('T', ' ').substring(0, Math.min(19, String.valueOf(last).length())));
            m.put("latestLogId", rs.getObject("latestLogId"));
            m.put("latestAgentId", rs.getObject("latestAgentId"));
            m.put("agentNames", rs.getString("agentNames"));
            m.put("agentIds", rs.getString("agentIds"));
            return m;
        });
        return Result.success(rows);
    }

    @GetMapping("/logs")
    @Operation(summary = "问答质量明细（分页）")
    public Result<PageResult<Map<String, Object>>> logs(@RequestParam(required = false) Long agentId,
                                                        @RequestParam(required = false) String q,
                                                        @RequestParam(required = false) Integer missOnly,
                                                        @RequestParam(defaultValue = "30") int days,
                                                        @RequestParam(defaultValue = "1") int page,
                                                        @RequestParam(defaultValue = "20") int size) {
        Timestamp from = cutoff(days);
        StringBuilder where = new StringBuilder(" WHERE l.created_at >= ?");
        List<Object> args = new ArrayList<>();
        args.add(from);
        if (agentId != null) { where.append(" AND l.agent_id = ?"); args.add(agentId); }
        if (missOnly != null && missOnly == 1) where.append(" AND l.miss = 1");
        if (q != null && !q.trim().isEmpty()) {
            where.append(" AND (l.question LIKE ? OR u.username LIKE ? OR u.nickname LIKE ?)");
            String like = "%" + q.trim() + "%";
            args.add(like); args.add(like); args.add(like);
        }
        String base = " FROM agent_chat_log l LEFT JOIN agent a ON a.id = l.agent_id"
                + " LEFT JOIN sys_user u ON u.id = l.user_id";
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*)" + base + where, Long.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(100, Math.max(1, size));
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(s);
        pageArgs.add((long) (p - 1) * s);
        List<Map<String, Object>> records = jdbcTemplate.query(
                "SELECT l.id, l.agent_id AS agentId, a.name AS agentName, l.user_id AS userId,"
                        + " u.username, u.nickname, l.question, l.hit_count AS hitCount, l.citation_count AS citationCount,"
                        + " l.answer_chars AS answerChars, l.latency_ms AS latencyMs, l.first_token_ms AS firstTokenMs, l.status, l.miss,"
                        + " l.handled, l.handle_note AS handleNote, l.feedback, l.created_at AS createdAt"
                        + base + where + " ORDER BY l.created_at DESC, l.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray(),
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("agentId", rs.getObject("agentId"));
                    m.put("agentName", rs.getString("agentName"));
                    m.put("userId", rs.getObject("userId"));
                    m.put("username", rs.getString("username"));
                    m.put("nickname", rs.getString("nickname"));
                    m.put("question", rs.getString("question"));
                    m.put("hitCount", rs.getInt("hitCount"));
                    m.put("citationCount", rs.getInt("citationCount"));
                    m.put("answerChars", rs.getInt("answerChars"));
                    m.put("latencyMs", rs.getInt("latencyMs"));
                    m.put("firstTokenMs", rs.getObject("firstTokenMs"));
                    m.put("status", rs.getString("status"));
                    m.put("miss", rs.getInt("miss"));
                    m.put("handled", rs.getInt("handled"));
                    m.put("handleNote", rs.getString("handleNote"));
                    Object fb = rs.getObject("feedback");
                    m.put("feedback", fb);
                    Object ct = rs.getTimestamp("createdAt");
                    m.put("createdAt", ct == null ? null : String.valueOf(ct).replace('T', ' ').substring(0, Math.min(19, String.valueOf(ct).length())));
                    return m;
                });
        return Result.success(new PageResult<>(records, total == null ? 0 : total, p, s));
    }

    @GetMapping("/suggestions")
    @Operation(summary = "知识库补充任务列表")
    public Result<PageResult<Map<String, Object>>> suggestions(@RequestParam(required = false) String status,
                                                               @RequestParam(defaultValue = "1") int page,
                                                               @RequestParam(defaultValue = "10") int size) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.trim().isEmpty()) { where.append(" AND s.status = ?"); args.add(status.trim()); }
        String base = " FROM agent_kb_suggestion s LEFT JOIN agent a ON a.id = s.agent_id LEFT JOIN kb k ON k.id = s.kb_id";
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*)" + base + where, Long.class, args.toArray());
        int p = Math.max(1, page);
        int s = Math.min(100, Math.max(1, size));
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(s);
        pageArgs.add((long) (p - 1) * s);
        List<Map<String, Object>> records = jdbcTemplate.query(
                "SELECT s.id, s.agent_id AS agentId, a.name AS agentName, s.log_id AS logId, s.question,"
                        + " s.draft_answer AS draftAnswer, s.kb_id AS kbId, k.name AS kbName, s.status,"
                        + " s.created_by AS createdBy, s.created_at AS createdAt, s.updated_at AS updatedAt"
                        + base + where + " ORDER BY s.created_at DESC, s.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray(),
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("agentId", rs.getObject("agentId"));
                    m.put("agentName", rs.getString("agentName"));
                    m.put("logId", rs.getObject("logId"));
                    m.put("question", rs.getString("question"));
                    m.put("draftAnswer", rs.getString("draftAnswer"));
                    m.put("kbId", rs.getObject("kbId"));
                    m.put("kbName", rs.getString("kbName"));
                    m.put("status", rs.getString("status"));
                    m.put("createdBy", rs.getObject("createdBy"));
                    Object ct = rs.getTimestamp("createdAt");
                    m.put("createdAt", ct == null ? null : String.valueOf(ct).replace('T', ' ').substring(0, Math.min(19, String.valueOf(ct).length())));
                    Object ut = rs.getTimestamp("updatedAt");
                    m.put("updatedAt", ut == null ? null : String.valueOf(ut).replace('T', ' ').substring(0, Math.min(19, String.valueOf(ut).length())));
                    return m;
                });
        return Result.success(new PageResult<>(records, total == null ? 0 : total, p, s));
    }

    @PostMapping("/suggestions")
    @Operation(summary = "把未命中问题转为知识库补充任务")
    public Result<Map<String, Object>> createSuggestion(@RequestBody Map<String, Object> body, Authentication auth) {
        Long logId = longOrNull(body.get("logId"));
        Long agentId = longOrNull(body.get("agentId"));
        String question = body.get("question") == null ? "" : String.valueOf(body.get("question")).trim();
        String draftAnswer = body.get("draftAnswer") == null ? "" : String.valueOf(body.get("draftAnswer")).trim();
        Long kbId = longOrNull(body.get("kbId"));
        AgentChatLog log = null;
        if (logId != null) {
            log = chatLogMapper.selectById(logId);
            if (log == null) throw new BusinessException(404, "问答记录不存在");
            if (agentId == null) agentId = log.getAgentId();
            if (question.isEmpty() && log.getQuestion() != null) question = log.getQuestion();
        }
        if (question.isEmpty()) throw new BusinessException(400, "问题内容不能为空");
        if (question.length() > 1000) question = question.substring(0, 1000);
        Long uid = auth != null && auth.getPrincipal() instanceof Long ? (Long) auth.getPrincipal() : null;
        LocalDateTime now = LocalDateTime.now();
        AgentKbSuggestion s = new AgentKbSuggestion();
        s.setAgentId(agentId);
        s.setLogId(logId);
        s.setQuestion(question);
        s.setDraftAnswer(draftAnswer);
        s.setKbId(kbId);
        s.setStatus("pending");
        s.setCreatedBy(uid);
        s.setCreatedAt(now);
        s.setUpdatedAt(now);
        suggestionMapper.insert(s);
        // 标记同智能体同问题的未命中日志为已处理（已转补充任务）
        String note = "已转知识库补充任务 #" + s.getId();
        jdbcTemplate.update(
                "UPDATE agent_chat_log SET handled=1, handled_by=?, handled_at=?, handle_note=?"
                        + " WHERE miss=1 AND handled=0 AND question=?"
                        + (agentId != null ? " AND agent_id=?" : ""),
                agentId != null
                        ? new Object[]{uid, Timestamp.valueOf(now), note, question, agentId}
                        : new Object[]{uid, Timestamp.valueOf(now), note, question});
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", s.getId());
        out.put("status", s.getStatus());
        out.put("question", s.getQuestion());
        return Result.success(out);
    }

    @PutMapping("/suggestions/{id}")
    @Operation(summary = "更新补充任务（补充答案 / 采纳 / 忽略）")
    public Result<Map<String, Object>> updateSuggestion(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        AgentKbSuggestion s = suggestionMapper.selectById(id);
        if (s == null) throw new BusinessException(404, "补充任务不存在");
        if (body.get("status") != null) {
            String st = String.valueOf(body.get("status")).trim();
            if (!"pending".equals(st) && !"adopted".equals(st) && !"ignored".equals(st)) {
                throw new BusinessException(400, "无效的状态");
            }
            s.setStatus(st);
        }
        if (body.get("draftAnswer") != null) s.setDraftAnswer(String.valueOf(body.get("draftAnswer")));
        if (body.get("kbId") != null) s.setKbId(longOrNull(body.get("kbId")));
        s.setUpdatedAt(LocalDateTime.now());
        suggestionMapper.updateById(s);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", s.getId());
        out.put("status", s.getStatus());
        out.put("draftAnswer", s.getDraftAnswer());
        out.put("kbId", s.getKbId());
        return Result.success(out);
    }

    @PostMapping("/suggestions/{id}/draft")
    @Operation(summary = "AI 依据知识库原文起草参考答案")
    public Result<Map<String, Object>> draftAnswer(@PathVariable Long id) {
        AgentKbSuggestion s = suggestionMapper.selectById(id);
        if (s == null) throw new BusinessException(404, "补充任务不存在");
        List<Long> kbIds = new ArrayList<>();
        if (s.getKbId() != null) {
            kbIds.add(s.getKbId());
        } else if (s.getAgentId() != null) {
            Agent a = agentMapper.selectById(s.getAgentId());
            if (a != null && a.getKbIds() != null) {
                for (String part : a.getKbIds().split(",")) {
                    Long kid = longOrNull(part.trim());
                    if (kid != null) kbIds.add(kid);
                }
            }
        }
        if (kbIds.isEmpty()) {
            for (Kb k : kbMapper.selectList(new LambdaQueryWrapper<Kb>().eq(Kb::getStatus, "ok"))) {
                if (k.getChunkCount() != null && k.getChunkCount() > 0) kbIds.add(k.getId());
                if (kbIds.size() >= 20) break;
            }
        }
        List<KbSearchService.Hit> hits = new ArrayList<>();
        try {
            if (!kbIds.isEmpty()) hits = searchService.search(kbIds, s.getQuestion(), 5);
        } catch (Exception ignore) {
        }
        if (hits.isEmpty()) {
            throw new BusinessException(400, "知识库中未检索到与该问题相关的制度原文，请人工填写参考答案");
        }
        StringBuilder ctx = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            KbSearchService.Hit h = hits.get(i);
            ctx.append('[').append(i + 1).append("] ");
            if ("qa".equals(h.type)) ctx.append("问：").append(h.q).append("\n答：").append(h.a);
            else ctx.append(h.txt);
            ctx.append("\n\n");
        }
        String sys = "你是无锡职业技术大学知识库编辑。仅依据给出的参考资料，为待补充问题起草一段简洁、准确、可直接入库的参考答案；"
                + "资料不足的部分不要编造，可提示咨询主管部门。只输出答案正文，不要标题。";
        String usr = "待补充问题：" + s.getQuestion() + "\n\n参考资料：\n" + ctx;
        String text;
        try {
            text = llm.chatStream(sys, usr, r -> { }, d -> { });
        } catch (Exception e) {
            throw new BusinessException(503, "AI 起草暂不可用，请稍后重试或人工填写");
        }
        s.setDraftAnswer(text == null ? "" : text.trim());
        s.setUpdatedAt(LocalDateTime.now());
        suggestionMapper.updateById(s);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("draftAnswer", s.getDraftAnswer());
        out.put("sourceCount", hits.size());
        return Result.success(out);
    }

    @GetMapping("/office-feedback")
    @Operation(summary = "AI 办事反馈列表与统计（差评处理闭环）")
    public Result<Map<String, Object>> officeFeedback(@RequestParam(required = false) String status,
                                                      @RequestParam(required = false) String q,
                                                      @RequestParam(defaultValue = "30") int days,
                                                      @RequestParam(defaultValue = "1") int page,
                                                      @RequestParam(defaultValue = "20") int size) {
        Timestamp from = cutoff(days);
        Map<String, Object> summary = jdbcTemplate.query(
                "SELECT COUNT(*) AS rated,"
                        + " COALESCE(SUM(CASE WHEN feedback=1 THEN 1 ELSE 0 END),0) AS upCount,"
                        + " COALESCE(SUM(CASE WHEN feedback=-1 THEN 1 ELSE 0 END),0) AS downCount,"
                        + " COALESCE(SUM(CASE WHEN feedback=-1 AND feedback_handled=1 THEN 1 ELSE 0 END),0) AS handledCount,"
                        + " COALESCE(SUM(CASE WHEN feedback=-1 AND feedback_handled=0 THEN 1 ELSE 0 END),0) AS pendingCount"
                        + " FROM office_guide WHERE feedback IS NOT NULL AND created_at >= ?",
                new Object[]{from},
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    if (!rs.next()) {
                        m.put("rated", 0); m.put("upCount", 0); m.put("downCount", 0);
                        m.put("handledCount", 0); m.put("pendingCount", 0);
                        return m;
                    }
                    m.put("rated", rs.getLong("rated"));
                    m.put("upCount", rs.getLong("upCount"));
                    m.put("downCount", rs.getLong("downCount"));
                    m.put("handledCount", rs.getLong("handledCount"));
                    m.put("pendingCount", rs.getLong("pendingCount"));
                    return m;
                });
        long up = num(summary.get("upCount"));
        long down = num(summary.get("downCount"));
        summary.put("satisfaction", (up + down) > 0 ? round4((double) up / (up + down)) : null);

        StringBuilder where = new StringBuilder(" WHERE g.feedback IS NOT NULL AND g.created_at >= ?");
        List<Object> args = new ArrayList<>();
        args.add(from);
        String st = status == null ? "" : status.trim();
        if ("pending".equals(st)) where.append(" AND g.feedback=-1 AND g.feedback_handled=0");
        else if ("down".equals(st)) where.append(" AND g.feedback=-1");
        else if ("handled".equals(st)) where.append(" AND g.feedback=-1 AND g.feedback_handled=1");
        if (q != null && !q.trim().isEmpty()) {
            where.append(" AND (g.question LIKE ? OR g.user_name LIKE ? OR u.username LIKE ? OR u.nickname LIKE ?)");
            String like = "%" + q.trim() + "%";
            args.add(like); args.add(like); args.add(like); args.add(like);
        }
        String base = " FROM office_guide g LEFT JOIN sys_user u ON u.id = g.user_id";
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*)" + base + where, Long.class, args.toArray());
        int p = Math.max(1, page);
        int sz = Math.min(100, Math.max(1, size));
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(sz);
        pageArgs.add((long) (p - 1) * sz);
        List<Map<String, Object>> records = jdbcTemplate.query(
                "SELECT g.id, g.user_id AS userId, g.user_name AS userName, u.username, u.nickname,"
                        + " g.scenario_key AS scenarioKey, g.question, g.guide_json AS guideJson,"
                        + " g.template_name AS templateName, g.status AS guideStatus,"
                        + " g.feedback, g.feedback_reason AS feedbackReason, g.feedback_note AS feedbackNote,"
                        + " g.feedback_at AS feedbackAt, g.feedback_handled AS feedbackHandled,"
                        + " g.feedback_handle_note AS feedbackHandleNote, g.feedback_handled_at AS feedbackHandledAt,"
                        + " g.created_at AS createdAt"
                        + base + where
                        + " ORDER BY CASE WHEN g.feedback=-1 AND g.feedback_handled=0 THEN 0 ELSE 1 END,"
                        + " g.feedback_at DESC, g.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray(),
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    Object fb = rs.getObject("feedback");
                    m.put("id", rs.getLong("id"));
                    m.put("userId", rs.getObject("userId"));
                    m.put("userName", rs.getString("userName"));
                    m.put("username", rs.getString("username"));
                    m.put("nickname", rs.getString("nickname"));
                    m.put("scenarioKey", rs.getString("scenarioKey"));
                    m.put("question", rs.getString("question"));
                    m.put("answerSummary", guideSummary(rs.getString("guideJson")));
                    m.put("templateName", rs.getString("templateName"));
                    m.put("guideStatus", rs.getString("guideStatus"));
                    m.put("feedback", fb);
                    m.put("feedbackReason", rs.getString("feedbackReason"));
                    m.put("feedbackNote", rs.getString("feedbackNote"));
                    m.put("feedbackAt", tsStr(rs.getTimestamp("feedbackAt")));
                    m.put("feedbackHandled", rs.getInt("feedbackHandled"));
                    m.put("feedbackHandleNote", rs.getString("feedbackHandleNote"));
                    m.put("feedbackHandledAt", tsStr(rs.getTimestamp("feedbackHandledAt")));
                    m.put("createdAt", tsStr(rs.getTimestamp("createdAt")));
                    return m;
                });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("records", new PageResult<>(records, total == null ? 0 : total, p, sz));
        return Result.success(out);
    }

    @PutMapping("/office-feedback/{id}/handle")
    @Operation(summary = "处理 AI 办事差评（填写改进说明，自动用于优化后续同类回答）")
    public Result<Map<String, Object>> handleOfficeFeedback(@PathVariable Long id,
                                                            @RequestBody Map<String, Object> body,
                                                            Authentication auth) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM office_guide WHERE id=? AND feedback=-1", Integer.class, id);
        if (cnt == null || cnt == 0) throw new BusinessException(404, "办事差评不存在");
        boolean handled = body == null || body.get("handled") == null || Boolean.parseBoolean(String.valueOf(body.get("handled")));
        String note = body == null || body.get("note") == null ? "" : String.valueOf(body.get("note")).trim();
        if (note.length() > 1000) note = note.substring(0, 1000);
        if (handled && note.isEmpty()) note = "已人工处理";
        Long uid = auth != null && auth.getPrincipal() instanceof Long ? (Long) auth.getPrincipal() : null;
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        if (handled) {
            jdbcTemplate.update(
                    "UPDATE office_guide SET feedback_handled=1, feedback_handle_note=?, feedback_handled_by=?, feedback_handled_at=? WHERE id=?",
                    note, uid, now, id);
        } else {
            jdbcTemplate.update(
                    "UPDATE office_guide SET feedback_handled=0, feedback_handle_note=NULL, feedback_handled_by=NULL, feedback_handled_at=NULL WHERE id=?",
                    id);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("handled", handled ? 1 : 0);
        out.put("note", handled ? note : "");
        return Result.success(out);
    }

    @PostMapping("/office-feedback/{id}/suggestion")
    @Operation(summary = "把 AI 办事差评问题转为知识库补充任务")
    public Result<Map<String, Object>> officeFeedbackToSuggestion(@PathVariable Long id, Authentication auth) {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT id, question FROM office_guide WHERE id=? AND feedback=-1",
                new Object[]{id},
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("question", rs.getString("question"));
                    return m;
                });
        if (rows.isEmpty()) throw new BusinessException(404, "办事差评不存在");
        String question = rows.get(0).get("question") == null ? "" : String.valueOf(rows.get(0).get("question")).trim();
        if (question.length() > 1000) question = question.substring(0, 1000);
        Long uid = auth != null && auth.getPrincipal() instanceof Long ? (Long) auth.getPrincipal() : null;
        LocalDateTime now = LocalDateTime.now();
        AgentKbSuggestion s = new AgentKbSuggestion();
        s.setQuestion(question);
        s.setDraftAnswer("");
        s.setStatus("pending");
        s.setCreatedBy(uid);
        s.setCreatedAt(now);
        s.setUpdatedAt(now);
        suggestionMapper.insert(s);
        String note = "已转知识库补充任务 #" + s.getId();
        jdbcTemplate.update(
                "UPDATE office_guide SET feedback_handled=1, feedback_handle_note=?, feedback_handled_by=?, feedback_handled_at=? WHERE id=?",
                note, uid, Timestamp.valueOf(now), id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("suggestionId", s.getId());
        out.put("handled", 1);
        out.put("note", note);
        return Result.success(out);
    }

    private static String guideSummary(String guideJson) {
        if (guideJson == null || guideJson.trim().isEmpty()) return "";
        try {
            JsonNode n = OM.readTree(guideJson);
            String s = n.path("summary").asText("");
            return s.length() > 180 ? s.substring(0, 180) + "…" : s;
        } catch (Exception e) {
            return "";
        }
    }

    private static String tsStr(Timestamp ts) {
        if (ts == null) return "";
        String v = String.valueOf(ts).replace('T', ' ');
        return v.length() > 19 ? v.substring(0, 19) : v;
    }

    private static long num(Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0L;
    }

    private static double round4(double v) {
        return Math.round(v * 10000d) / 10000d;
    }

    private static Long longOrNull(Object o) {
        if (o == null) return null;
        try { return Long.valueOf(String.valueOf(o).trim()); } catch (Exception e) { return null; }
    }
}
