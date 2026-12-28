package com.wxut.agentplaza.service.content;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.config.WarehouseJdbcProvider;
import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.ContentSyncDoc;
import com.wxut.agentplaza.entity.ContentSyncRun;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.KbChunk;
import com.wxut.agentplaza.entity.KbFile;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.ContentSyncDocMapper;
import com.wxut.agentplaza.mapper.ContentSyncRunMapper;
import com.wxut.agentplaza.mapper.KbChunkMapper;
import com.wxut.agentplaza.mapper.KbFileMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.kb.KbEmbeddingService;
import com.wxut.agentplaza.service.kb.VectorCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 内容定时同步：把数据中台（81 PG usr_data）里 2026 年的
 *  - 门户新闻 t_wzqxt_xydtxw（含正文抓取）
 *  - 校内通知 t_xtbg_wdxxb（wdziml 13/14/15，标题 + 发布部门 + 日期 + 原文链接）
 * 增量同步到知识库（kb_file + kb_chunk raw 向量），并自动绑定到「知识助手」agent 133。
 * 管理后台配置 cron / 开关 / 年份 / 来源，支持预演、立即同步、台账与运行记录。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContentSyncService {

    private static final String STORE_ROOT = "/app/aicenter-kb";
    private static final ZoneId CN = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DT_SHORT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String K_ENABLED = "content.sync.enabled";
    private static final String K_CRON = "content.sync.cron";
    private static final String K_SOURCES = "content.sync.sources";
    private static final String K_YEAR = "content.sync.year";
    private static final String K_NEWS_KB = "content.sync.newsKbId";
    private static final String K_NOTICE_KB = "content.sync.noticeKbId";
    private static final String K_AGENT = "content.sync.agentId";
    private static final String DEFAULT_CRON = "0 0 3 * * ?";
    private static final String DEFAULT_YEAR = "2026";
    private static final String DEFAULT_SOURCES = "news,notice";
    private static final Long DEFAULT_NEWS_KB = 41L;
    private static final Long DEFAULT_NOTICE_KB = 42L;
    private static final Long DEFAULT_AGENT = 133L;
    private static final String NOTICE_URL_PREFIX = "https://xtbg.wxit.edu.cn/spa/document/index.jsp?id=";
    private static final int MAX_DETAIL_ROWS = 600;
    private static final int CHUNK_SIZE = 800;
    private static final int EMBED_DIM_EXPECT = 2560;

    private final WarehouseJdbcProvider warehouse;
    private final ContentSyncDocMapper docMapper;
    private final ContentSyncRunMapper runMapper;
    private final KbMapper kbMapper;
    private final KbFileMapper fileMapper;
    private final KbChunkMapper chunkMapper;
    private final AgentMapper agentMapper;
    private final SysConfigService configService;
    private final KbEmbeddingService embedding;
    private final NewsArticleFetcher fetcher;
    private final ObjectMapper om = new ObjectMapper();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "content-sync-scheduler");
            t.setDaemon(true);
            return t;
        }
    });
    private ScheduledFuture<?> scheduled;
    private volatile LocalDateTime nextRunAt;

    @PostConstruct
    public void init() {
        reschedule();
    }

    @PreDestroy
    public void shutdown() {
        try { if (scheduled != null) scheduled.cancel(false); } catch (Exception ignore) {}
        scheduler.shutdownNow();
    }

    // ================= config / status =================

    private String cfg(String key, String def) {
        try {
            String v = configService.getByKey(key).getConfigValue();
            return v == null ? def : v;
        } catch (Exception e) {
            return def;
        }
    }

    private boolean isEnabled() {
        return "true".equalsIgnoreCase(cfg(K_ENABLED, "false").trim());
    }

    private String cronCfg() {
        String c = cfg(K_CRON, DEFAULT_CRON).trim();
        return c.isEmpty() ? DEFAULT_CRON : c;
    }

    private String yearCfg() {
        String y = cfg(K_YEAR, DEFAULT_YEAR).trim();
        if (!y.matches("\\d{4}")) return DEFAULT_YEAR;
        return y;
    }

    private List<String> sourcesCfg() {
        String raw = cfg(K_SOURCES, DEFAULT_SOURCES);
        List<String> out = new ArrayList<String>();
        for (String s : raw.split(",")) {
            String v = s.trim();
            if (("news".equals(v) || "notice".equals(v)) && !out.contains(v)) out.add(v);
        }
        if (out.isEmpty()) { out.add("news"); out.add("notice"); }
        return out;
    }

    private Long newsKbIdCfg() {
        return parseLong(cfg(K_NEWS_KB, String.valueOf(DEFAULT_NEWS_KB)), DEFAULT_NEWS_KB);
    }

    private Long noticeKbIdCfg() {
        return parseLong(cfg(K_NOTICE_KB, String.valueOf(DEFAULT_NOTICE_KB)), DEFAULT_NOTICE_KB);
    }

    private Long agentIdCfg() {
        return parseLong(cfg(K_AGENT, String.valueOf(DEFAULT_AGENT)), DEFAULT_AGENT);
    }

    private static Long parseLong(String v, Long def) {
        try {
            if (v == null || v.trim().isEmpty()) return def;
            return Long.valueOf(v.trim());
        } catch (Exception e) { return def; }
    }

    private String newsKbName() {
        return "校园新闻库（" + yearCfg() + "）";
    }

    private String noticeKbName() {
        return "校内通知库（" + yearCfg() + "）";
    }

    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        boolean enabled = isEnabled();
        out.put("enabled", enabled);
        out.put("cron", cronCfg());
        out.put("year", yearCfg());
        out.put("sources", sourcesCfg());
        out.put("running", running.get());
        out.put("serverTime", LocalDateTime.now(CN).format(DT));
        out.put("nextRunAt", enabled && nextRunAt != null ? nextRunAt.format(DT) : null);

        Map<String, Object> counts = new LinkedHashMap<String, Object>();
        counts.put("news", emptyCount());
        counts.put("notice", emptyCount());
        try {
            List<Map<String, Object>> rows = docMapper.selectMaps(new QueryWrapper<ContentSyncDoc>()
                    .select("job", "state", "COUNT(*) AS n").groupBy("job", "state"));
            for (Map<String, Object> row : rows) {
                String job = str(row.get("job"));
                String state = str(row.get("state"));
                int n = row.get("n") == null ? 0 : ((Number) row.get("n")).intValue();
                Map<String, Object> c = (Map<String, Object>) counts.get(job);
                if (c != null) {
                    c.put(state, ((Number) c.get(state)).intValue() + n);
                    c.put("total", ((Number) c.get("total")).intValue() + n);
                }
            }
        } catch (Exception e) {
            log.warn("[content-sync] count docs failed: {}", e.getMessage());
        }
        out.put("counts", counts);

        Long newsKbId = newsKbIdCfg();
        Long noticeKbId = noticeKbIdCfg();
        out.put("newsKb", kbInfo(newsKbId, newsKbName()));
        out.put("noticeKb", kbInfo(noticeKbId, noticeKbName()));

        Long agentId = agentIdCfg();
        Map<String, Object> agent = new LinkedHashMap<String, Object>();
        agent.put("id", agentId);
        agent.put("name", "");
        agent.put("kbIds", "");
        agent.put("newsBound", false);
        agent.put("noticeBound", false);
        try {
            Agent a = agentId == null ? null : agentMapper.selectById(agentId);
            if (a != null) {
                agent.put("name", a.getName());
                agent.put("kbIds", a.getKbIds() == null ? "" : a.getKbIds());
                List<Long> ids = parseKbIds(a.getKbIds());
                agent.put("newsBound", ids.contains(newsKbId));
                agent.put("noticeBound", ids.contains(noticeKbId));
            }
        } catch (Exception ignore) {}
        out.put("agent", agent);

        List<ContentSyncRun> runs = runMapper.selectList(new QueryWrapper<ContentSyncRun>().orderByDesc("id").last("LIMIT 1"));
        out.put("lastRun", runs.isEmpty() ? null : runSummary(runs.get(0)));
        return out;
    }

    private Map<String, Object> emptyCount() {
        Map<String, Object> c = new LinkedHashMap<String, Object>();
        c.put("total", 0);
        c.put("done", 0);
        c.put("failed", 0);
        return c;
    }

    private Map<String, Object> kbInfo(Long kbId, String fallbackName) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", kbId);
        m.put("name", fallbackName);
        m.put("exists", false);
        m.put("fileCount", 0);
        m.put("chunkCount", 0);
        m.put("qaCount", 0);
        m.put("sizeBytes", 0);
        try {
            Kb kb = kbId == null ? null : kbMapper.selectById(kbId);
            if (kb != null) {
                m.put("name", kb.getName());
                m.put("exists", true);
                m.put("fileCount", kb.getFileCount() == null ? 0 : kb.getFileCount());
                m.put("chunkCount", kb.getChunkCount() == null ? 0 : kb.getChunkCount());
                m.put("qaCount", kb.getQaCount() == null ? 0 : kb.getQaCount());
                m.put("sizeBytes", kb.getSizeBytes() == null ? 0 : kb.getSizeBytes());
            }
        } catch (Exception ignore) {}
        return m;
    }

    public synchronized Map<String, Object> updateConfig(Map<String, Object> body, Long operator) {
        if (body == null) body = new HashMap<String, Object>();
        if (body.containsKey("cron")) {
            String c = String.valueOf(body.get("cron") == null ? "" : body.get("cron")).trim();
            if (c.isEmpty()) throw new IllegalArgumentException("cron 不能为空");
            try { CronExpression.parse(c); } catch (Exception e) {
                throw new IllegalArgumentException("cron 表达式无效（示例：0 0 3 * * ?）");
            }
            configService.updateByKey(K_CRON, c);
        }
        if (body.containsKey("year")) {
            String y = String.valueOf(body.get("year") == null ? "" : body.get("year")).trim();
            if (!y.matches("20\\d{2}")) throw new IllegalArgumentException("年份格式应为 4 位数字，如 2026");
            int yi = Integer.parseInt(y);
            if (yi < 2018 || yi > 2035) throw new IllegalArgumentException("年份范围应在 2018-2035 之间");
            configService.updateByKey(K_YEAR, y);
        }
        if (body.containsKey("sources")) {
            Object v = body.get("sources");
            List<String> srcs = new ArrayList<String>();
            if (v instanceof List) {
                for (Object o : (List<?>) v) {
                    String s = String.valueOf(o).trim();
                    if (("news".equals(s) || "notice".equals(s)) && !srcs.contains(s)) srcs.add(s);
                }
            } else if (v != null) {
                for (String s : String.valueOf(v).split(",")) {
                    String x = s.trim();
                    if (("news".equals(x) || "notice".equals(x)) && !srcs.contains(x)) srcs.add(x);
                }
            }
            if (srcs.isEmpty()) throw new IllegalArgumentException("至少选择一个同步来源");
            configService.updateByKey(K_SOURCES, joinComma(srcs));
        }
        if (body.containsKey("enabled")) {
            Object v = body.get("enabled");
            boolean en = v instanceof Boolean ? ((Boolean) v)
                    : ("true".equalsIgnoreCase(String.valueOf(v)) || "1".equals(String.valueOf(v)));
            configService.updateByKey(K_ENABLED, en ? "true" : "false");
        }
        reschedule();
        log.info("[content-sync] config updated by {}", operator);
        return status();
    }

    public synchronized void reschedule() {
        if (scheduled != null) {
            try { scheduled.cancel(false); } catch (Exception ignore) {}
            scheduled = null;
        }
        nextRunAt = null;
        if (!isEnabled()) return;
        try {
            CronExpression ce = CronExpression.parse(cronCfg());
            LocalDateTime now = LocalDateTime.now(CN);
            LocalDateTime next = ce.next(now);
            if (next == null) return;
            nextRunAt = next;
            long delay = Math.max(1000L, Duration.between(now, next).toMillis());
            scheduled = scheduler.schedule(new Runnable() {
                public void run() {
                    try {
                        if (running.compareAndSet(false, true)) {
                            Thread t = new Thread(new Runnable() {
                                public void run() {
                                    try {
                                        runInternal("all", "schedule", "sync", null);
                                    } catch (Exception e) {
                                        log.error("[content-sync] scheduled run failed", e);
                                    } finally {
                                        running.set(false);
                                        reschedule();
                                    }
                                }
                            }, "content-sync-scheduled");
                            t.setDaemon(true);
                            t.start();
                        } else {
                            log.info("[content-sync] scheduled run skipped: previous still running");
                            reschedule();
                        }
                    } catch (Exception e) {
                        log.error("[content-sync] schedule trigger failed", e);
                        reschedule();
                    }
                }
            }, delay, TimeUnit.MILLISECONDS);
            log.info("[content-sync] next scheduled run at {}", next.format(DT));
        } catch (Exception e) {
            log.warn("[content-sync] reschedule failed: {}", e.getMessage());
        }
    }

    // ================= test / preview / sync entry =================

    public Map<String, Object> testConnection() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        long t0 = System.currentTimeMillis();
        try {
            int year = Integer.parseInt(yearCfg());
            int newsCount = countNews(year);
            int noticeCount = countNotice(year);
            out.put("ok", true);
            out.put("message", "数仓连接正常：" + year + " 年门户新闻 " + newsCount + " 条，校内通知 " + noticeCount + " 条");
            out.put("year", year);
            out.put("newsCount", newsCount);
            out.put("noticeCount", noticeCount);
            out.put("costMs", System.currentTimeMillis() - t0);
        } catch (Exception e) {
            out.put("ok", false);
            out.put("message", "数仓连接失败：" + safeMsg(e));
            out.put("costMs", System.currentTimeMillis() - t0);
        }
        return out;
    }

    public Map<String, Object> runPreview(String job) {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("同步任务正在执行中，请稍候再试");
        }
        try {
            return runInternal(job, "preview", "preview", null);
        } finally {
            running.set(false);
        }
    }

    public Map<String, Object> startAsync(String job, Long operator) {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("同步任务正在执行中，请稍候再试");
        }
        final String j = normalizeJob(job);
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    runInternal(j, "manual", "sync", operator);
                } catch (Exception e) {
                    log.error("[content-sync] manual run failed", e);
                } finally {
                    running.set(false);
                    reschedule();
                }
            }
        }, "content-sync-manual");
        t.setDaemon(true);
        t.start();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", true);
        out.put("message", "同步任务已启动，稍后刷新查看进度");
        out.put("job", j);
        return out;
    }

    private static String normalizeJob(String job) {
        if (job == null) return "all";
        String j = job.trim().toLowerCase(Locale.ROOT);
        if ("news".equals(j) || "notice".equals(j)) return j;
        return "all";
    }

    private List<String> jobsToRun(String job) {
        String j = normalizeJob(job);
        if ("news".equals(j)) return Collections.singletonList("news");
        if ("notice".equals(j)) return Collections.singletonList("notice");
        return sourcesCfg();
    }

    // ================= run engine =================

    private static class Item {
        String job;
        String docId;
        String title;
        String category;
        String releaseTime;
        String date;
        String url;
        String dept;
        String hash;
    }

    private static class Acc {
        int total, newCount, updatedCount, unchangedCount, skippedCount, failedCount;
        List<Map<String, Object>> details = new ArrayList<Map<String, Object>>();
        Map<String, int[]> byJob = new LinkedHashMap<String, int[]>();
        void ensureJob(String job) {
            if (!byJob.containsKey(job)) byJob.put(job, new int[4]); // new, updated, unchanged, failed
        }
        void detail(String job, Item it, String action, String message) {
            if (details.size() >= MAX_DETAIL_ROWS) return;
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("job", job);
            m.put("docId", it == null ? "" : it.docId);
            m.put("title", it == null ? "" : it.title);
            m.put("category", it == null ? "" : it.category);
            m.put("releaseTime", it == null ? "" : it.releaseTime);
            m.put("action", action);
            m.put("message", message == null ? "" : message);
            details.add(m);
        }
        void changed(String job, String action) {
            ensureJob(job);
            if ("new".equals(action)) { newCount++; byJob.get(job)[0]++; }
            else if ("updated".equals(action)) { updatedCount++; byJob.get(job)[1]++; }
            else if ("failed".equals(action)) { failedCount++; byJob.get(job)[3]++; }
        }
    }

    private Map<String, Object> runInternal(String job, String trigger, String mode, Long operator) {
        ContentSyncRun run = new ContentSyncRun();
        run.setJob(normalizeJob(job));
        run.setTriggerType(trigger);
        run.setMode(mode);
        run.setStatus("running");
        run.setTotalCount(0);
        run.setNewCount(0);
        run.setUpdatedCount(0);
        run.setUnchangedCount(0);
        run.setSkippedCount(0);
        run.setFailedCount(0);
        run.setSummary("开始执行");
        LocalDateTime started = LocalDateTime.now(CN);
        run.setStartedAt(started);
        runMapper.insert(run);

        Acc acc = new Acc();
        boolean preview = "preview".equals(mode);
        List<String> jobs = jobsToRun(job);
        String status = "success";
        try {
            if (preview) {
                for (String j : jobs) previewJob(j, acc);
                run.setSummary("预演完成：新增 " + acc.newCount + "，更新 " + acc.updatedCount
                        + "，无变化 " + acc.unchangedCount + "，跳过 " + acc.skippedCount);
            } else {
                Long newsKbId = null, noticeKbId = null;
                int year = Integer.parseInt(yearCfg());
                for (String j : jobs) {
                    if ("news".equals(j)) {
                        newsKbId = ensureKb(newsKbIdCfg(), newsKbName(),
                                year + "年学校门户网站新闻正文合集（锡职要闻、院部快讯、媒体聚焦、人才招聘），支持按标题、栏目、发布日期溯源。",
                                K_NEWS_KB);
                        syncJob(j, year, newsKbId, run, acc);
                    } else if ("notice".equals(j)) {
                        noticeKbId = ensureKb(noticeKbIdCfg(), noticeKbName(),
                                year + "年学校OA校内通知（部门通知、公示公告）标题索引库，含发布部门、发布日期与原文链接。",
                                K_NOTICE_KB);
                        syncJob(j, year, noticeKbId, run, acc);
                    }
                }
                if (newsKbId != null) {
                    syncKbStats(newsKbId);
                    bindAgent(agentIdCfg(), newsKbId);
                }
                if (noticeKbId != null) {
                    syncKbStats(noticeKbId);
                    bindAgent(agentIdCfg(), noticeKbId);
                }
                if (acc.failedCount > 0) {
                    status = (acc.newCount + acc.updatedCount + acc.unchangedCount) > 0 ? "partial" : "failed";
                }
                String breakdown = breakdown(acc);
                run.setSummary((status.equals("success") ? "同步完成" : "同步部分失败")
                        + "：新增 " + acc.newCount + "，更新 " + acc.updatedCount
                        + "，无变化 " + acc.unchangedCount + "，跳过 " + acc.skippedCount
                        + "，失败 " + acc.failedCount + (breakdown.isEmpty() ? "" : "（" + breakdown + "）"));
            }
        } catch (Exception e) {
            status = "failed";
            run.setSummary("执行失败：" + safeMsg(e));
            log.error("[content-sync] run failed", e);
        }
        run.setStatus(status);
        run.setTotalCount(acc.total);
        run.setNewCount(acc.newCount);
        run.setUpdatedCount(acc.updatedCount);
        run.setUnchangedCount(acc.unchangedCount);
        run.setSkippedCount(acc.skippedCount);
        run.setFailedCount(acc.failedCount);
        run.setFinishedAt(LocalDateTime.now(CN));
        try { run.setDetailJson(om.writeValueAsString(acc.details)); } catch (Exception ignore) {}
        runMapper.updateById(run);
        log.info("[content-sync] run#{} {} job={} trigger={} total={} new={} updated={} unchanged={} failed={}",
                run.getId(), mode, run.getJob(), trigger, acc.total, acc.newCount, acc.updatedCount, acc.unchangedCount, acc.failedCount);
        Map<String, Object> out = runSummary(run);
        out.put("running", false);
        return out;
    }

    private String breakdown(Acc acc) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, int[]> e : acc.byJob.entrySet()) {
            if (sb.length() > 0) sb.append("；");
            int[] v = e.getValue();
            sb.append("news".equals(e.getKey()) ? "新闻" : "通知")
                    .append(" 新增").append(v[0]).append("/更新").append(v[1])
                    .append("/无变化").append(v[2]).append("/失败").append(v[3]);
        }
        return sb.toString();
    }

    private void previewJob(String job, Acc acc) {
        int year = Integer.parseInt(yearCfg());
        List<Item> items = "news".equals(job) ? loadNews(year) : loadNotices(year);
        acc.total += items.size();
        acc.ensureJob(job);
        Map<String, ContentSyncDoc> ledger = ledgerMap(job);
        Map<String, KbFile> existingFiles = "news".equals(job) ? existingNewsFileMap(newsKbIdCfg()) : new HashMap<String, KbFile>();
        for (Item it : items) {
            ContentSyncDoc d = ledger.get(it.docId);
            if (d != null && "done".equals(d.getState())) {
                if (eq(it.hash, d.getDocHash())) { acc.unchangedCount++; acc.byJob.get(job)[2]++; }
                else { acc.updatedCount++; acc.byJob.get(job)[1]++; acc.detail(job, it, "updated", "内容有变化，将更新知识块"); }
                continue;
            }
            if (d == null && "news".equals(job) && existingFiles.containsKey(normTitle(it.title))) {
                acc.unchangedCount++; acc.byJob.get(job)[2]++;
                continue;
            }
            if (d != null && d.getKbFileId() != null) {
                acc.updatedCount++; acc.byJob.get(job)[1]++; acc.detail(job, it, "updated", "上次失败/待更新，将重新入库");
            } else {
                acc.newCount++; acc.byJob.get(job)[0]++; acc.detail(job, it, "new", "将新增入库");
            }
        }
        acc.skippedCount += 0;
    }

    private void syncJob(String job, int year, Long kbId, ContentSyncRun run, Acc acc) {
        List<Item> items = "news".equals(job) ? loadNews(year) : loadNotices(year);
        acc.total += items.size();
        acc.ensureJob(job);
        Map<String, ContentSyncDoc> ledger = ledgerMap(job);
        Map<String, KbFile> existingFiles = "news".equals(job) ? existingNewsFileMap(kbId) : new HashMap<String, KbFile>();
        LocalDateTime now = LocalDateTime.now(CN);
        int processed = 0;
        for (Item it : items) {
            processed++;
            ContentSyncDoc d = ledger.get(it.docId);
            KbFile file = null;
            if (d != null && d.getKbFileId() != null) {
                file = fileMapper.selectById(d.getKbFileId());
            }
            if (d == null && "news".equals(job)) {
                KbFile matched = existingFiles.get(normTitle(it.title));
                if (matched != null) {
                    // 既有 1000 篇新闻文件早于台账创建：补登记台账，不重复嵌入
                    ContentSyncDoc nd = new ContentSyncDoc();
                    nd.setJob(job);
                    nd.setDocId(it.docId);
                    nd.setTitle(trunc(it.title, 500));
                    nd.setCategory(trunc(it.category, 120));
                    nd.setReleaseTime(trunc(it.releaseTime, 40));
                    nd.setDocHash(it.hash);
                    nd.setKbId(kbId);
                    nd.setKbFileId(matched.getId());
                    nd.setState("done");
                    nd.setSyncedAt(now);
                    nd.setCreatedAt(now);
                    nd.setUpdatedAt(now);
                    try { docMapper.insert(nd); } catch (Exception ignore) {}
                    ledger.put(it.docId, nd);
                    acc.unchangedCount++; acc.byJob.get(job)[2]++;
                    continue;
                }
            }
            boolean alreadyDone = d != null && "done".equals(d.getState())
                    && eq(it.hash, d.getDocHash()) && file != null;
            if (alreadyDone) {
                acc.unchangedCount++; acc.byJob.get(job)[2]++;
                continue;
            }
            boolean isNew = (file == null);
            String action = isNew ? "new" : "updated";
            try {
                KbFile stored = writeItemToKb(job, kbId, it, file);
                if (d == null) {
                    d = new ContentSyncDoc();
                    d.setJob(job);
                    d.setDocId(it.docId);
                    d.setCreatedAt(now);
                    ledger.put(it.docId, d);
                }
                d.setTitle(trunc(it.title, 500));
                d.setCategory(trunc(it.category, 120));
                d.setReleaseTime(trunc(it.releaseTime, 40));
                d.setDocHash(it.hash);
                d.setKbId(kbId);
                d.setKbFileId(stored.getId());
                d.setState("done");
                d.setErrorMsg(null);
                d.setSyncedAt(LocalDateTime.now(CN));
                d.setUpdatedAt(LocalDateTime.now(CN));
                if (d.getId() == null) docMapper.insert(d); else docMapper.updateById(d);
                acc.changed(job, action);
                acc.detail(job, it, action, isNew ? "已新增入库" : "已更新知识块");
            } catch (Exception e) {
                String em = safeMsg(e);
                log.warn("[content-sync] {} doc {} failed: {}", job, it.docId, em);
                try {
                    if (d == null) {
                        d = new ContentSyncDoc();
                        d.setJob(job);
                        d.setDocId(it.docId);
                        d.setCreatedAt(now);
                        ledger.put(it.docId, d);
                    }
                    d.setTitle(trunc(it.title, 500));
                    d.setCategory(trunc(it.category, 120));
                    d.setReleaseTime(trunc(it.releaseTime, 40));
                    d.setDocHash(it.hash);
                    d.setKbId(kbId);
                    d.setState("failed");
                    d.setErrorMsg(trunc(em, 500));
                    d.setUpdatedAt(LocalDateTime.now(CN));
                    if (d.getId() == null) docMapper.insert(d); else docMapper.updateById(d);
                } catch (Exception ignore) {}
                acc.changed(job, "failed");
                acc.detail(job, it, "failed", em);
            }
            if (processed % 25 == 0) {
                run.setTotalCount(acc.total);
                run.setNewCount(acc.newCount);
                run.setUpdatedCount(acc.updatedCount);
                run.setUnchangedCount(acc.unchangedCount);
                run.setSkippedCount(acc.skippedCount);
                run.setFailedCount(acc.failedCount);
                run.setSummary("同步中 " + processed + "/" + items.size() + "：新增 " + acc.newCount
                        + "，更新 " + acc.updatedCount + "，失败 " + acc.failedCount);
                try { runMapper.updateById(run); } catch (Exception ignore) {}
            }
        }
    }

    // ================= source loaders =================

    private int countNews(int year) {
        JdbcTemplate jt = warehouse.get();
        String sql = "SELECT COUNT(*) FROM usr_data.t_wzqxt_xydtxw WHERE fwsj >= ? AND fwsj < ? "
                + "AND COALESCE(zt,'') NOT IN ('回收站文章','定稿') AND COALESCE(dke_op_type,'') <> 'd'";
        Long n = jt.queryForObject(sql, Long.class, new Object[]{yearStartTs(year), yearStartTs(year + 1)});
        return n == null ? 0 : n.intValue();
    }

    private int countNotice(int year) {
        JdbcTemplate jt = warehouse.get();
        String sql = "SELECT COUNT(*) FROM usr_data.t_xtbg_wdxxb WHERE wdziml IN (13,14,15) AND wdzt IN (1,2) "
                + "AND COALESCE(dke_op_type,'') <> 'd' AND sxrq >= ? AND sxrq < ?";
        Long n = jt.queryForObject(sql, Long.class, new Object[]{year + "-01-01", (year + 1) + "-01-01"});
        return n == null ? 0 : n.intValue();
    }

    private static Timestamp yearStartTs(int year) {
        return Timestamp.valueOf(year + "-01-01 00:00:00");
    }

    private List<Item> loadNews(int year) {
        String sql = "SELECT id, bt, lmmc, fwsj, xybtxxfbfwlj FROM usr_data.t_wzqxt_xydtxw "
                + "WHERE fwsj >= ? AND fwsj < ? AND COALESCE(zt,'') NOT IN ('回收站文章','定稿') "
                + "AND COALESCE(dke_op_type,'') <> 'd' ORDER BY fwsj DESC, id DESC";
        List<Item> out = warehouse.get().query(sql, new RowMapper<Item>() {
            public Item mapRow(ResultSet rs, int rowNum) throws SQLException {
                Item it = new Item();
                it.job = "news";
                it.docId = String.valueOf(rs.getLong("id"));
                it.title = clean(rs.getString("bt"));
                it.category = clean(rs.getString("lmmc"));
                Timestamp ts = rs.getTimestamp("fwsj");
                it.releaseTime = ts == null ? "" : ts.toLocalDateTime().format(DT);
                it.date = it.releaseTime.length() >= 10 ? it.releaseTime.substring(0, 10) : "";
                String u = rs.getString("xybtxxfbfwlj");
                it.url = u == null ? "" : u.trim();
                it.dept = "";
                it.hash = sha256("news|" + it.docId + "|" + it.title + "|" + it.category + "|" + it.releaseTime + "|" + it.url);
                return it;
            }
        }, new Object[]{yearStartTs(year), yearStartTs(year + 1)});
        return out;
    }

    private List<Item> loadNotices(int year) {
        String sql = "SELECT id, wdbt, wdziml, sxrq FROM usr_data.t_xtbg_wdxxb "
                + "WHERE wdziml IN (13,14,15) AND wdzt IN (1,2) AND COALESCE(dke_op_type,'') <> 'd' "
                + "AND sxrq >= ? AND sxrq < ? ORDER BY sxrq DESC, id DESC";
        List<Item> out = warehouse.get().query(sql, new RowMapper<Item>() {
            public Item mapRow(ResultSet rs, int rowNum) throws SQLException {
                Item it = new Item();
                it.job = "notice";
                it.docId = String.valueOf(rs.getLong("id"));
                String rawTitle = clean(rs.getString("wdbt"));
                String dept = "";
                String cleanTitle = rawTitle;
                if (rawTitle.startsWith("【")) {
                    int idx = rawTitle.indexOf('】');
                    if (idx > 1) {
                        dept = rawTitle.substring(1, idx).trim();
                        cleanTitle = rawTitle.substring(idx + 1).trim();
                    }
                }
                if (cleanTitle.isEmpty()) cleanTitle = rawTitle;
                it.title = rawTitle;
                it.dept = dept;
                it.category = "校内通知";
                String d = rs.getString("sxrq");
                d = d == null ? "" : d.trim();
                if (d.length() > 10) d = d.substring(0, 10);
                it.releaseTime = d;
                it.date = d;
                it.url = NOTICE_URL_PREFIX + it.docId;
                it.hash = sha256("notice|" + it.docId + "|" + rawTitle + "|" + it.releaseTime + "|" + it.url);
                // 使用清理后的标题生成正文的临时字段：保存到 dept 之外的 title 处理在 chunks 中完成
                return it;
            }
        }, new Object[]{year + "-01-01", (year + 1) + "-01-01"});
        return out;
    }

    // ================= KB storage =================

    private Long ensureKb(Long configuredId, String name, String desc, String configKey) {
        // 以库名（含年份）为准定位目标库：切换年份时自动新建当年库，避免覆盖上一年库
        Kb kb = null;
        List<Kb> byName = kbMapper.selectList(new QueryWrapper<Kb>().eq("name", name).last("LIMIT 1"));
        if (!byName.isEmpty()) kb = byName.get(0);
        if (kb != null) {
            if (configuredId == null || !kb.getId().equals(configuredId)) {
                configService.updateByKey(configKey, String.valueOf(kb.getId()));
            }
            return kb.getId();
        }
        LocalDateTime now = LocalDateTime.now(CN);
        Kb n = new Kb();
        n.setName(name);
        n.setDescription(desc);
        n.setOwnerUserId(1L);
        n.setVisibility("public");
        n.setStatus("ok");
        n.setFileCount(0);
        n.setChunkCount(0);
        n.setQaCount(0);
        n.setSizeBytes(0L);
        n.setCreatedAt(now);
        n.setUpdatedAt(now);
        kbMapper.insert(n);
        if (n.getId() != null && !n.getId().equals(configuredId)) {
            configService.updateByKey(configKey, String.valueOf(n.getId()));
        }
        log.info("[content-sync] created kb id={} name={}", n.getId(), name);
        return n.getId();
    }

    private KbFile writeItemToKb(String job, Long kbId, Item it, KbFile existing) throws Exception {
        String docName;
        String chunkHeader;
        String fileContent;
        String fileName;
        String dateForName = it.date.isEmpty() ? "unknown" : it.date;
        String safeTitle = safeFilename(stripDept(it), 70);
        if ("news".equals(job)) {
            String body = fetcher.fetchBody(it.url, it.category);
            boolean titleOnly = body == null || body.trim().isEmpty();
            if (titleOnly) body = "本条为标题索引：来源页面暂未抓取到正文，请以原文链接为准。";
            docName = trunc(it.title, 200);
            chunkHeader = "《" + it.title + "》\n" + nvl(it.category) + "｜" + dateForName + "\n";
            fileName = dateForName + "_" + safeTitle + ".md";
            fileContent = "# " + it.title + "\n\n"
                    + "- 栏目：" + nvl(it.category) + "\n"
                    + "- 发布时间：" + nvl(it.releaseTime) + "\n"
                    + "- 原文链接：" + nvl(it.url) + "\n\n"
                    + body;
        } else {
            String cleanTitle = stripDept(it);
            String dept = it.dept == null || it.dept.isEmpty() ? "学校" : it.dept;
            docName = trunc(it.title, 200);
            chunkHeader = "《" + cleanTitle + "》\n校内通知｜" + dateForName + "\n发布部门：" + dept + "\n原文链接：" + it.url;
            fileName = dateForName + "_" + it.docId + "_" + safeTitle + ".md";
            fileContent = "# " + it.title + "\n\n"
                    + "- 栏目：校内通知\n"
                    + "- 发布部门：" + dept + "\n"
                    + "- 发布日期：" + nvl(it.releaseTime) + "\n"
                    + "- 原文链接：" + it.url + "\n\n"
                    + "本条为校内通知标题索引（来源：学校办公自动化系统），正文请通过原文链接查看。";
        }
        if (fileName.length() > 190) fileName = fileName.substring(0, 180) + ".md";

        List<String> chunks;
        if ("news".equals(job)) {
            // 重新拼装正文：fileContent 去掉头部后的部分
            String body = extractFileBody(fileContent);
            List<String> parts = splitText(body, CHUNK_SIZE);
            chunks = new ArrayList<String>();
            for (String p : parts) chunks.add(chunkHeader + p);
        } else {
            chunks = Collections.singletonList(chunkHeader);
        }
        List<byte[]> vectors = new ArrayList<byte[]>();
        for (String c : chunks) {
            List<float[]> vecs = embedding.embed(Collections.singletonList(c));
            float[] v = (vecs == null || vecs.isEmpty()) ? null : vecs.get(0);
            if (v == null || v.length < 100) {
                throw new IllegalStateException("向量生成失败（返回维度异常）");
            }
            vectors.add(KbEmbeddingService.toBlob(v));
        }

        LocalDateTime now = LocalDateTime.now(CN);
        byte[] contentBytes = fileContent.getBytes(StandardCharsets.UTF_8);
        KbFile kf = existing;
        boolean created = false;
        if (kf == null) {
            kf = new KbFile();
            kf.setKbId(kbId);
            kf.setName(trunc(fileName, 200));
            kf.setExt("md");
            kf.setSizeBytes((long) contentBytes.length);
            kf.setPath("");
            kf.setStatus("done");
            kf.setStage("store");
            kf.setChunkCount(chunks.size());
            kf.setQaCount(0);
            kf.setUploadedBy(1L);
            kf.setCreatedAt(now);
            fileMapper.insert(kf);
            created = true;
        }
        Path dir = Paths.get(STORE_ROOT, String.valueOf(kbId));
        Files.createDirectories(dir);
        Path path = dir.resolve(kf.getId() + ".md");
        Files.write(path, contentBytes);
        kf.setName(trunc(fileName, 200));
        kf.setExt("md");
        kf.setSizeBytes((long) contentBytes.length);
        kf.setPath(path.toString());
        kf.setStatus("done");
        kf.setStage("store");
        kf.setChunkCount(chunks.size());
        kf.setQaCount(0);
        kf.setErrorMsg(null);
        fileMapper.updateById(kf);

        try {
            chunkMapper.delete(new QueryWrapper<KbChunk>().eq("file_id", kf.getId()));
            String clause = ("news".equals(job) ? nvl(it.category) : "校内通知") + " · " + dateForName;
            for (int i = 0; i < chunks.size(); i++) {
                KbChunk c = new KbChunk();
                c.setKbId(kbId);
                c.setFileId(kf.getId());
                c.setChunkType("raw");
                c.setSeq(i);
                c.setContent(chunks.get(i));
                c.setDocName(trunc(docName, 200));
                c.setCategory(trunc("news".equals(job) ? it.category : "校内通知", 50));
                c.setClauseNo(trunc(clause, 60));
                c.setEmbedding(vectors.get(i));
                c.setCreatedAt(now);
                chunkMapper.insert(c);
            }
        } catch (Exception e) {
            if (created) {
                try { chunkMapper.delete(new QueryWrapper<KbChunk>().eq("file_id", kf.getId())); } catch (Exception ignore) {}
                try { fileMapper.deleteById(kf.getId()); } catch (Exception ignore) {}
                try { Files.deleteIfExists(path); } catch (Exception ignore) {}
            }
            throw e;
        }
        VectorCache.invalidate(kbId);
        return kf;
    }

    private static String extractFileBody(String fileContent) {
        int idx = fileContent.indexOf("\n\n", fileContent.indexOf("- 原文链接："));
        if (idx >= 0 && idx + 2 < fileContent.length()) return fileContent.substring(idx + 2);
        return fileContent;
    }

    private static String stripDept(Item it) {
        if (!"notice".equals(it.job)) return it.title;
        String t = it.title == null ? "" : it.title;
        if (t.startsWith("【")) {
            int idx = t.indexOf('】');
            if (idx > 1 && idx + 1 < t.length()) return t.substring(idx + 1).trim();
        }
        return t;
    }

    private void syncKbStats(Long kbId) {
        try {
            Kb kb = kbMapper.selectById(kbId);
            if (kb == null) return;
            List<Map<String, Object>> rows = fileMapper.selectMaps(new QueryWrapper<KbFile>()
                    .select("COUNT(*) AS c", "COALESCE(SUM(size_bytes),0) AS s").eq("kb_id", kbId));
            long fileCount = 0, sizeBytes = 0;
            if (!rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                fileCount = r.get("c") == null ? 0 : ((Number) r.get("c")).longValue();
                sizeBytes = r.get("s") == null ? 0 : ((Number) r.get("s")).longValue();
            }
            long chunkCount = chunkMapper.selectCount(new QueryWrapper<KbChunk>().eq("kb_id", kbId));
            long qaCount = chunkMapper.selectCount(new QueryWrapper<KbChunk>().eq("kb_id", kbId).eq("chunk_type", "qa"));
            kb.setFileCount((int) fileCount);
            kb.setChunkCount((int) chunkCount);
            kb.setQaCount((int) qaCount);
            kb.setSizeBytes(sizeBytes);
            kb.setStatus("ok");
            kb.setUpdatedAt(LocalDateTime.now(CN));
            kbMapper.updateById(kb);
            VectorCache.invalidate(kbId);
        } catch (Exception e) {
            log.warn("[content-sync] sync kb stats failed kb={}: {}", kbId, e.getMessage());
        }
    }

    private void bindAgent(Long agentId, Long kbId) {
        if (agentId == null || kbId == null || agentId <= 0 || kbId <= 0) return;
        try {
            Agent agent = agentMapper.selectById(agentId);
            if (agent == null || !"native-rag".equals(agent.getAgentType())) return;
            List<Long> ids = parseKbIds(agent.getKbIds());
            if (ids.contains(kbId)) return;
            ids.add(kbId);
            Agent upd = new Agent();
            upd.setId(agentId);
            upd.setKbIds(joinKbIds(ids));
            agentMapper.updateById(upd);
            log.info("[content-sync] bound kb {} to agent {}", kbId, agentId);
        } catch (Exception e) {
            log.warn("[content-sync] bind agent failed: {}", e.getMessage());
        }
    }

    private static List<Long> parseKbIds(String s) {
        List<Long> out = new ArrayList<Long>();
        if (s == null) return out;
        for (String part : s.split(",")) {
            String p = part.trim();
            if (!p.isEmpty()) {
                try { out.add(Long.valueOf(p)); } catch (Exception ignore) {}
            }
        }
        return out;
    }

    private static String joinKbIds(List<Long> ids) {
        LinkedHashSet<Long> set = new LinkedHashSet<Long>(ids);
        StringBuilder sb = new StringBuilder();
        for (Long id : set) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        return sb.toString();
    }

    // ================= ledger maps =================

    private Map<String, ContentSyncDoc> ledgerMap(String job) {
        List<ContentSyncDoc> rows = docMapper.selectList(new QueryWrapper<ContentSyncDoc>().eq("job", job));
        Map<String, ContentSyncDoc> map = new HashMap<String, ContentSyncDoc>();
        for (ContentSyncDoc d : rows) map.put(d.getDocId(), d);
        return map;
    }

    /**
     * 既有的 2026 门户新闻（1000 篇）在台账表建立前已通过一次性脚本入库。
     * 通过 kb_chunk.doc_name（标题）建立标题到 kb_file 的映射，供台账补登记与避免重复嵌入。
     */
    private Map<String, KbFile> existingNewsFileMap(Long kbId) {
        Map<String, KbFile> out = new HashMap<String, KbFile>();
        try {
            List<Map<String, Object>> rows = chunkMapper.selectMaps(new QueryWrapper<KbChunk>()
                    .select("file_id", "doc_name").eq("kb_id", kbId));
            Map<Long, String> fileTitle = new HashMap<Long, String>();
            for (Map<String, Object> r : rows) {
                Object fid = r.containsKey("file_id") ? r.get("file_id") : r.get("fileId");
                Object dn = r.containsKey("doc_name") ? r.get("doc_name") : r.get("docName");
                if (fid instanceof Number && dn != null) {
                    fileTitle.put(((Number) fid).longValue(), String.valueOf(dn));
                }
            }
            if (fileTitle.isEmpty()) return out;
            List<KbFile> files = fileMapper.selectList(new QueryWrapper<KbFile>().in("id", fileTitle.keySet()));
            for (KbFile f : files) {
                String title = fileTitle.get(f.getId());
                if (title != null) out.put(normTitle(title), f);
            }
        } catch (Exception e) {
            log.warn("[content-sync] build existing news map failed: {}", e.getMessage());
        }
        return out;
    }

    // ================= admin queries =================

    public Map<String, Object> docs(int page, int size, String job, String state, String keyword) {
        if (page < 1) page = 1;
        if (size < 1) size = 20;
        if (size > 100) size = 100;
        QueryWrapper<ContentSyncDoc> w = new QueryWrapper<ContentSyncDoc>();
        if (job != null && ("news".equals(job) || "notice".equals(job))) w.eq("job", job);
        if (state != null && !state.trim().isEmpty()) w.eq("state", state.trim());
        if (keyword != null && !keyword.trim().isEmpty()) w.like("title", keyword.trim());
        w.orderByDesc("synced_at").orderByDesc("id");
        Page<ContentSyncDoc> p = new Page<ContentSyncDoc>(page, size);
        Page<ContentSyncDoc> res = docMapper.selectPage(p, w);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("records", res.getRecords());
        out.put("items", res.getRecords());
        out.put("total", res.getTotal());
        out.put("page", page);
        out.put("size", size);
        return out;
    }

    public List<Map<String, Object>> runs() {
        List<ContentSyncRun> list = runMapper.selectList(new QueryWrapper<ContentSyncRun>()
                .orderByDesc("id").last("LIMIT 30"));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (ContentSyncRun r : list) out.add(runSummary(r));
        return out;
    }

    public Map<String, Object> runDetail(Long id) {
        ContentSyncRun r = runMapper.selectById(id);
        if (r == null) throw new IllegalArgumentException("运行记录不存在");
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("run", runSummary(r));
        List<Map<String, Object>> details = new ArrayList<Map<String, Object>>();
        if (r.getDetailJson() != null && !r.getDetailJson().trim().isEmpty()) {
            try {
                details = om.readValue(r.getDetailJson(), new TypeReference<List<Map<String, Object>>>() {});
            } catch (Exception ignore) {}
        }
        out.put("details", details);
        return out;
    }

    private Map<String, Object> runSummary(ContentSyncRun r) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", r.getId());
        m.put("job", r.getJob());
        m.put("triggerType", r.getTriggerType());
        m.put("mode", r.getMode());
        m.put("status", r.getStatus());
        m.put("totalCount", zero(r.getTotalCount()));
        m.put("newCount", zero(r.getNewCount()));
        m.put("updatedCount", zero(r.getUpdatedCount()));
        m.put("unchangedCount", zero(r.getUnchangedCount()));
        m.put("skippedCount", zero(r.getSkippedCount()));
        m.put("failedCount", zero(r.getFailedCount()));
        m.put("summary", r.getSummary());
        m.put("startedAt", r.getStartedAt() == null ? null : r.getStartedAt().format(DT));
        m.put("finishedAt", r.getFinishedAt() == null ? null : r.getFinishedAt().format(DT));
        return m;
    }

    private static int zero(Integer n) { return n == null ? 0 : n; }

    // ================= text utils =================

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String nvl(String s) { return s == null ? "" : s; }

    private static String trunc(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String normTitle(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        String t = s.toLowerCase(Locale.ROOT);
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }
        return sb.toString();
    }

    private static String safeFilename(String s, int max) {
        if (s == null) return "doc";
        String t = s.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").replaceAll("_+", "_").trim();
        t = t.replaceAll("^_+|_+$", "");
        if (t.isEmpty()) t = "doc";
        if (t.length() > max) t = t.substring(0, max);
        return t;
    }

    private static String joinComma(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        return sb.toString();
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }

    private static String safeMsg(Throwable e) {
        String m = e == null ? "" : e.getMessage();
        if (m == null) m = e == null ? "" : e.getClass().getSimpleName();
        return m.length() > 300 ? m.substring(0, 300) : m;
    }

    /** 按段落聚合切分，单段过长时按 CHUNK_SIZE 滑窗硬切（重叠 80 字）。 */
    private static List<String> splitText(String text, int max) {
        List<String> out = new ArrayList<String>();
        if (text == null || text.trim().isEmpty()) return out;
        String[] paras = text.split("\\n+");
        StringBuilder cur = new StringBuilder();
        for (String raw : paras) {
            String p = raw.trim();
            if (p.isEmpty()) continue;
            if (p.length() > max) {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
                int step = Math.max(100, max - 80);
                for (int i = 0; i < p.length(); i += step) {
                    int end = Math.min(p.length(), i + max);
                    out.add(p.substring(i, end));
                    if (end >= p.length()) break;
                }
                continue;
            }
            if (cur.length() > 0 && cur.length() + 1 + p.length() > max) {
                out.add(cur.toString());
                cur.setLength(0);
            }
            if (cur.length() > 0) cur.append('\n');
            cur.append(p);
        }
        if (cur.length() > 0) out.add(cur.toString());
        if (out.isEmpty()) out.add(text.trim());
        return out;
    }
}
