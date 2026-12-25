package com.wxut.agentplaza.service.quota;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.exception.QuotaExceededException;
import com.wxut.agentplaza.mapper.QuotaUsageMapper;
import com.wxut.agentplaza.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 对话 token 每日配额（spec: token-daily-quota-design）。
 * 配置单一来源 sys_config: llm.quota（≤60s TTL 缓存，热更新）；
 * 账本 llm_usage_daily（MySQL CURDATE() 唯一时钟）；全链路 fail-open。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaService {

    public static final String CONFIG_KEY = "llm.quota";
    private static final long TTL_MS = 60_000L;
    private static final long DEFAULT_LIMIT = 50000L;

    private final SysConfigService configService;
    private final QuotaUsageMapper usageMapper;
    private final ObjectMapper om = new ObjectMapper();

    private volatile QuotaConfig cached;
    private volatile long cachedAt;

    public static class QuotaConfig {
        public boolean enabled = false;
        public Map<String, Long> daily = new LinkedHashMap<String, Long>();
        public long defaultLimit = DEFAULT_LIMIT;
    }

    /** 读配置（缓存 ≤60s）；键不存在/解析失败 → disabled + 默认值，不抛。 */
    public QuotaConfig getConfig() {
        QuotaConfig c = cached;
        if (c != null && System.currentTimeMillis() - cachedAt < TTL_MS) return c;
        QuotaConfig out = new QuotaConfig();
        try {
            String raw = configService.getByKey(CONFIG_KEY).getConfigValue();
            JsonNode root = om.readTree(raw == null || raw.trim().isEmpty() ? "{}" : raw);
            out.enabled = root.path("enabled").asBoolean(false);
            JsonNode daily = root.path("daily");
            Iterator<String> it = daily.fieldNames();
            while (it.hasNext()) {
                String role = it.next();
                out.daily.put(role, daily.path(role).asLong(DEFAULT_LIMIT));
            }
            out.defaultLimit = root.path("default").asLong(DEFAULT_LIMIT);
        } catch (Exception e) {
            log.debug("[quota] config unavailable, disabled: {}", e.getMessage());
        }
        cached = out;
        cachedAt = System.currentTimeMillis();
        return out;
    }

    /** 角色每日上限；无匹配取 default；-1 = 不限。 */
    public long limitFor(String role) {
        QuotaConfig c = getConfig();
        Long v = role == null ? null : c.daily.get(role);
        return v == null ? c.defaultLimit : v;
    }

    /** 前台 /quota/me：今日额度与用量。 */
    public Map<String, Object> me(Long userId, String role) {
        QuotaConfig c = getConfig();
        long limit = limitFor(role);
        long used = 0;
        if (userId != null) {
            try { used = usageMapper.todayTotal(userId); } catch (Exception e) { log.warn("[quota] used read failed: {}", e.getMessage()); }
        }
        boolean unlimited = limit < 0;
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("enabled", c.enabled);
        out.put("unlimited", unlimited);
        out.put("limit", limit);
        out.put("used", used);
        out.put("remaining", unlimited ? -1 : Math.max(0, limit - used));
        out.put("date", LocalDate.now().toString());
        return out;
    }

    /** 对话入口预检：超额抛 QuotaExceededException；其余任何异常放行（fail-open）。 */
    public void assertNotExhausted(Long userId, String role) {
        if (userId == null) return;
        try {
            QuotaConfig c = getConfig();
            if (!c.enabled) return;
            long limit = limitFor(role);
            if (limit < 0) return;
            long used = usageMapper.todayTotal(userId);
            if (used >= limit) throw new QuotaExceededException();
        } catch (QuotaExceededException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[quota] check failed, fail-open: {}", e.getMessage());
        }
    }

    /** 记账（enabled=false 也记）；userId 为空跳过；异常只记日志不影响对话。 */
    public void record(Long userId, long prompt, long completion) {
        if (userId == null) return;
        try {
            usageMapper.upsertUsage(userId, Math.max(0, prompt), Math.max(0, completion));
        } catch (Exception e) {
            log.warn("[quota] record failed: {}", e.getMessage());
        }
    }
}
