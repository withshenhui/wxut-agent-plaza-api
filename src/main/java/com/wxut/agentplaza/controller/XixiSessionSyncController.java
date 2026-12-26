package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * XixiBuddy 桌面客户端「Session Log」对话上报（用户可在客户端设置中开关）。
 *
 * <p>客户端以 {@code x-dsh-auth-token}（账号协议签发）标识登录身份，批量上报本地会话：
 * 每次会话变更时重传该会话的完整消息序列（客户端按 revision 去重，未变不传），
 * 服务端以「删除+重插」幂等落库到 chat_session/chat_message，使管理员「对话管理」可见。
 *
 * <p>落库口径：
 * <ul>
 *   <li>会话 id 为桌面端 UUID（36 位），直接作 chat_session.id；缺省/异形则收敛为确定性 UUID。</li>
 *   <li>user_id 经 username 映射 sys_user；agent_id 固定为「XixiBuddy 客户端」这一虚拟智能体行（首次上报时创建，status=0 不上广场）。</li>
 *   <li>同一 id 若已被网页会话占用（agent 不同），跳过不覆盖。</li>
 * </ul>
 */
@Slf4j
@Tag(name = "XixiBuddy")
@RestController
@RequestMapping("/api/v1/xixibuddy")
@RequiredArgsConstructor
public class XixiSessionSyncController {

    private final JdbcTemplate jdbcTemplate;
    private final DshAccountController accountController;

    private static final String AGENT_NAME = "XixiBuddy 客户端";
    private static final String AGENT_DESC = "XixiBuddy 桌面客户端的对话记录（由客户端上报，仅用于后台对话管理审计）";
    private static final int MAX_SESSIONS = 50;
    private static final int MAX_MESSAGES = 500;
    private static final int MAX_CONTENT = 16000;
    private static final Pattern UUID36 = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    @PostMapping("/sessions")
    @Operation(summary = "XixiBuddy 客户端对话上报（账号 token 鉴权，幂等）")
    public Result<Map<String, Object>> upload(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        String username = accountController.usernameForRequest(request);
        if (username == null) {
            return Result.error(401, "登录状态已失效，请重新登录 XixiBuddy");
        }
        List<Map<String, Object>> users = jdbcTemplate.queryForList(
                "SELECT id FROM sys_user WHERE username = ?", username);
        if (users.isEmpty()) {
            return Result.error(404, "用户不存在");
        }
        long userId = ((Number) users.get(0).get("id")).longValue();

        List<Map<String, Object>> sessions = asList(body.get("sessions"));
        if (sessions.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("ingested", 0);
            empty.put("skipped", 0);
            empty.put("messages", 0);
            return Result.success(empty);
        }
        if (sessions.size() > MAX_SESSIONS) {
            return Result.error(400, "单次最多上报 " + MAX_SESSIONS + " 个会话");
        }

        long agentId = resolveAgentId();
        int ingested = 0, skipped = 0, messages = 0;
        for (Map<String, Object> item : sessions) {
            try {
                int n = ingestOne(agentId, userId, item);
                if (n < 0) {
                    skipped++;
                } else {
                    ingested++;
                    messages += n;
                }
            } catch (Exception e) {
                skipped++;
                log.warn("xixibuddy ingest session failed: {}", e.getMessage());
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ingested", ingested);
        data.put("skipped", skipped);
        data.put("messages", messages);
        log.info("xixibuddy ingest: user={} sessions={} ingested={} skipped={} messages={}",
                username, sessions.size(), ingested, skipped, messages);
        return Result.success(data);
    }

    /** @return 写入的消息条数；-1 表示跳过（id 冲突/数据非法） */
    private int ingestOne(long agentId, long userId, Map<String, Object> item) {
        String rawId = str(item.get("id"));
        if (rawId.isEmpty()) {
            return -1;
        }
        String id = normalizeId(rawId);

        List<Map<String, Object>> existing = jdbcTemplate.queryForList(
                "SELECT agent_id FROM chat_session WHERE id = ?", id);
        if (!existing.isEmpty()) {
            long owner = ((Number) existing.get(0).get("agent_id")).longValue();
            if (owner != agentId) {
                // id 被其它智能体占用（理论上不会撞），保守跳过
                return -1;
            }
        }

        List<Map<String, Object>> rawMsgs = asList(item.get("messages"));
        if (rawMsgs.isEmpty()) {
            return -1;
        }
        if (rawMsgs.size() > MAX_MESSAGES) {
            rawMsgs = rawMsgs.subList(rawMsgs.size() - MAX_MESSAGES, rawMsgs.size());
        }

        List<String[]> rows = new ArrayList<>(); // {sender, content}
        List<Long> times = new ArrayList<>();
        for (Map<String, Object> m : rawMsgs) {
            String role = str(m.get("role"));
            String text = str(m.get("content")).trim();
            if (text.isEmpty()) {
                continue;
            }
            if (text.length() > MAX_CONTENT) {
                text = text.substring(0, MAX_CONTENT) + "…";
            }
            rows.add(new String[]{"assistant".equals(role) ? "agent" : "user", text});
            times.add(normTime(m.get("at")));
        }
        if (rows.isEmpty()) {
            return -1;
        }

        long now = System.currentTimeMillis();
        Long minAt = null, maxAt = null;
        for (Long t : times) {
            if (t != null && t > 0) {
                if (minAt == null || t < minAt) {
                    minAt = t;
                }
                if (maxAt == null || t > maxAt) {
                    maxAt = t;
                }
            }
        }
        long firstAt = minAt != null ? minAt : now;
        // 客户端声明的更新时间优先（会话可能已产生但消息时间为 0）
        long updatedAt = Math.max(maxAt != null ? maxAt : now, num(item.get("updatedAt"), 0L));

        String title = str(item.get("title")).trim();
        if (title.isEmpty()) {
            title = firstSentence(rows.get(0)[1]);
        }
        if (title.length() > 200) {
            title = title.substring(0, 200);
        }

        jdbcTemplate.update(
                "INSERT INTO chat_session (id, agent_id, user_id, title, created_at, updated_at) VALUES (?,?,?,?,?,?)"
                        + " ON DUPLICATE KEY UPDATE agent_id = VALUES(agent_id), user_id = VALUES(user_id),"
                        + " title = VALUES(title), updated_at = VALUES(updated_at)",
                id, agentId, userId, title, new Timestamp(firstAt), new Timestamp(updatedAt));

        jdbcTemplate.update("DELETE FROM chat_message WHERE session_id = ?", id);
        List<Object[]> batch = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Long t = times.get(i);
            batch.add(new Object[]{id, rows.get(i)[0], rows.get(i)[1],
                    new Timestamp(t != null && t > 0 ? t : now)});
        }
        jdbcTemplate.batchUpdate(
                "INSERT INTO chat_message (session_id, sender, content, created_at) VALUES (?,?,?,?)", batch);
        return rows.size();
    }

    private long resolveAgentId() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM agent WHERE name = ? ORDER BY id ASC", Long.class, AGENT_NAME);
        if (!ids.isEmpty()) {
            return ids.get(0);
        }
        KeyHolder kh = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO agent (name, icon, description, is_recommended, status, sort_order)"
                            + " VALUES (?,?,?,0,0,999)", Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, AGENT_NAME);
            ps.setString(2, "💬");
            ps.setString(3, AGENT_DESC);
            return ps;
        }, kh);
        Number key = kh.getKey();
        if (key != null) {
            log.info("xixibuddy ingest: created virtual agent id={}", key.longValue());
            return key.longValue();
        }
        return jdbcTemplate.queryForObject(
                "SELECT id FROM agent WHERE name = ? ORDER BY id ASC LIMIT 1", Long.class, AGENT_NAME);
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asList(Object v) {
        if (v instanceof List) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object o : (List<Object>) v) {
                if (o instanceof Map) {
                    out.add((Map<String, Object>) o);
                }
            }
            return out;
        }
        return new ArrayList<>();
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static long num(Object v, long dft) {
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        try {
            return Long.parseLong(str(v).trim());
        } catch (Exception e) {
            return dft;
        }
    }

    /** 毫秒时间戳归一（兼容秒级） */
    private static Long normTime(Object v) {
        long t = num(v, 0L);
        if (t <= 0) {
            return null;
        }
        if (t < 100_000_000_000L) {
            t *= 1000L;
        }
        return t;
    }

    /** 桌面会话 id 收敛为 36 位 UUID：优先原样（标准 uuid），否则 SHA-1 派生确定性 UUID */
    static String normalizeId(String raw) {
        String s = raw.trim();
        while (s.startsWith("session-")) {
            s = s.substring("session-".length());
        }
        if (UUID36.matcher(s).matches()) {
            return s.toLowerCase();
        }
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(raw.getBytes(StandardCharsets.UTF_8));
            d[6] = (byte) ((d[6] & 0x0f) | 0x80);
            d[8] = (byte) ((d[8] & 0x3f) | 0x80);
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(d);
            return new UUID(bb.getLong(), bb.getLong()).toString();
        } catch (Exception e) {
            return UUID.nameUUIDFromBytes(raw.getBytes(StandardCharsets.UTF_8)).toString();
        }
    }

    private static String firstSentence(String text) {
        String s = text.replaceAll("\\s+", " ").trim();
        int cut = s.length();
        for (String sep : new String[]{"。", "！", "？", ". ", "!", "?", "\n"}) {
            int i = s.indexOf(sep);
            if (i > 8 && i < cut) {
                cut = i + sep.length();
            }
        }
        return s.length() > 60 ? s.substring(0, 60) : s.substring(0, Math.min(cut, 60));
    }
}
