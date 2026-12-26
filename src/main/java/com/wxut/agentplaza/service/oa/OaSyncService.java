package com.wxut.agentplaza.service.oa;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.KbChunk;
import com.wxut.agentplaza.entity.KbFile;
import com.wxut.agentplaza.entity.OaSyncDoc;
import com.wxut.agentplaza.entity.OaSyncRun;
import com.wxut.agentplaza.mapper.KbChunkMapper;
import com.wxut.agentplaza.mapper.KbFileMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.OaSyncDocMapper;
import com.wxut.agentplaza.mapper.OaSyncRunMapper;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.form.FormLlmService;
import com.wxut.agentplaza.service.kb.KbPipelineService;
import com.wxut.agentplaza.service.kb.KbTextExtractor;
import com.wxut.agentplaza.service.kb.VectorCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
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
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * OA 门户（xtbg.wxut.edu.cn）三个 tab 的 PDF 制度文件自动同步到知识库：
 * CAS 登录 → 分类列表 → 正文下载 → 去重 → 自动分类 → 写入 kb_file 并复用 KbPipelineService 生成问答/向量。
 * 支持预演、立即同步、进程内动态定时（后台改 cron/开关，不动服务器 crontab）、人工确认/改分类/忽略/重试。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OaSyncService {

    private static final String STORE_ROOT = "/app/aicenter-kb";
    private static final ZoneId CN = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String K_ENABLED = "oa.sync.enabled";
    private static final String K_CRON = "oa.sync.cron";
    private static final String K_MODE = "oa.sync.mode";
    private static final String K_USERNAME = "oa.sync.username";
    private static final String K_PASSWORD = "oa.sync.password";
    private static final String DEFAULT_CRON = "0 30 2 * * ?";
    private static final int MAX_DETAIL_ROWS = 600;
    private static final int PROBE_THREADS = 6;
    /** 当前同步范围：三个栏目的 2026 年全部文档。 */
    private static final String TARGET_YEAR = "2026";

    private final OaSyncDocMapper docMapper;
    private final OaSyncRunMapper runMapper;
    private final KbMapper kbMapper;
    private final KbFileMapper fileMapper;
    private final KbChunkMapper chunkMapper;
    private final KbPipelineService pipeline;
    private final KbTextExtractor extractor;
    private final SysConfigService configService;
    private final OaSyncCrypto crypto;
    private final OaClassifyService classifyService;
    private final FormLlmService llm;
    private final ObjectMapper om = new ObjectMapper();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "oa-sync-scheduler");
            t.setDaemon(true);
            return t;
        }
    });
    private ScheduledFuture<?> scheduled;
    private volatile LocalDateTime nextRunAt;

    public static class Source {
        public int categoryId;
        public String name;
        public String tab;
        /** OA cube 查询 ID：31→129 校级发文查询 / 33→139 部门发文查询 / 7→101 校级规章制度查询。 */
        public int customId;
        /** cube 行里的日期字段：129 用「生效时间」，139/101 用「文档创建时间」。 */
        public String dateField;
        Source(int id, String name, String tab, int customId, String dateField) {
            this.categoryId = id; this.name = name; this.tab = tab;
            this.customId = customId; this.dateField = dateField;
        }
    }

    public static final List<Source> SOURCES = Collections.unmodifiableList(Arrays.asList(
            new Source(31, "校级发文", "校级发文", 129, "生效时间"),
            new Source(33, "部门发文/规章制度", "部门发文/规章制度", 139, "文档创建时间"),
            new Source(7, "校级规章制度", "校级规章制度", 101, "文档创建时间")
    ));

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

    private String modeCfg() {
        String m = cfg(K_MODE, "rules").trim();
        return "all".equals(m) ? "all" : "rules";
    }

    private static void setInt(OaSyncRun r, String k, int v) {
        if ("total".equals(k)) r.setTotalCount(v);
        else if ("new".equals(k)) r.setNewCount(v);
        else if ("updated".equals(k)) r.setUpdatedCount(v);
        else if ("admitted".equals(k)) r.setAdmittedCount(v);
        else if ("pending".equals(k)) r.setPendingCount(v);
        else if ("skipped".equals(k)) r.setSkippedCount(v);
        else if ("unchanged".equals(k)) r.setUnchangedCount(v);
        else if ("failed".equals(k)) r.setFailedCount(v);
    }

    public Map<String, Object> status() {
        refreshStates();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        boolean enabled = isEnabled();
        out.put("enabled", enabled);
        out.put("cron", cronCfg());
        out.put("mode", modeCfg());
        out.put("username", cfg(K_USERNAME, ""));
        String pwdEnc = cfg(K_PASSWORD, "");
        out.put("hasPassword", pwdEnc != null && !pwdEnc.isEmpty());
        out.put("running", running.get());
        out.put("serverTime", LocalDateTime.now(CN).format(DT));
        out.put("nextRunAt", enabled && nextRunAt != null ? nextRunAt.format(DT) : null);
        out.put("llmReady", llm != null && llm.cfg().ready());
        out.put("storeRoot", STORE_ROOT);
        out.put("sources", sourceList());
        out.put("kbs", kbList());
        List<OaSyncRun> runs = runMapper.selectList(new QueryWrapper<OaSyncRun>()
                .orderByDesc("id").last("LIMIT 1"));
        out.put("lastRun", runs.isEmpty() ? null : runSummary(runs.get(0)));
        Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
        counts.put("total", 0); counts.put("pending_review", 0); counts.put("queued", 0);
        counts.put("processing", 0); counts.put("done", 0); counts.put("skipped", 0);
        counts.put("failed", 0); counts.put("ignored", 0);
        try {
            List<Map<String, Object>> rows = docMapper.selectMaps(new QueryWrapper<OaSyncDoc>()
                    .select("state AS s", "COUNT(*) AS n").groupBy("state"));
            int total = 0;
            for (Map<String, Object> row : rows) {
                String s = String.valueOf(row.get("s"));
                int n = row.get("n") == null ? 0 : ((Number) row.get("n")).intValue();
                counts.put(s, n);
                total += n;
            }
            counts.put("total", total);
        } catch (Exception e) {
            log.warn("oa sync count failed: {}", e.getMessage());
        }
        out.put("counts", counts);
        return out;
    }

    private List<Map<String, Object>> sourceList() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (Source s : SOURCES) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("categoryId", s.categoryId);
            m.put("name", s.name);
            m.put("tab", s.tab);
            list.add(m);
        }
        return list;
    }

    private List<Map<String, Object>> kbList() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        try {
            List<Kb> kbs = kbMapper.selectList(new QueryWrapper<Kb>().in("id", OaClassifyService.LABEL_KB.values()).orderByAsc("id"));
            for (Kb kb : kbs) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("id", kb.getId());
                m.put("name", kb.getName());
                m.put("fileCount", kb.getFileCount());
                m.put("qaCount", kb.getQaCount());
                list.add(m);
            }
        } catch (Exception ignore) {}
        return list;
    }

    public synchronized Map<String, Object> updateConfig(Map<String, Object> body, Long operator) {
        if (body == null) body = new HashMap<String, Object>();
        if (body.containsKey("cron")) {
            String c = String.valueOf(body.get("cron") == null ? "" : body.get("cron")).trim();
            if (c.isEmpty()) throw new IllegalArgumentException("cron 不能为空");
            try { CronExpression.parse(c); } catch (Exception e) { throw new IllegalArgumentException("cron 表达式无效（示例：0 30 2 * * ?）"); }
            configService.updateByKey(K_CRON, c);
        }
        if (body.containsKey("mode")) {
            String m = String.valueOf(body.get("mode"));
            if (!"rules".equals(m) && !"all".equals(m)) throw new IllegalArgumentException("入库口径仅支持 rules / all");
            configService.updateByKey(K_MODE, m);
        }
        if (body.containsKey("username")) {
            String u = String.valueOf(body.get("username") == null ? "" : body.get("username")).trim();
            configService.updateByKey(K_USERNAME, u);
        }
        if (body.containsKey("password")) {
            String p = String.valueOf(body.get("password") == null ? "" : body.get("password"));
            if (!p.isEmpty()) configService.updateByKey(K_PASSWORD, crypto.encrypt(p));
        }
        if (Boolean.TRUE.equals(body.get("clearPassword"))) configService.updateByKey(K_PASSWORD, "");
        if (body.containsKey("enabled")) {
            Object v = body.get("enabled");
            boolean en = v instanceof Boolean ? ((Boolean) v) : ("true".equalsIgnoreCase(String.valueOf(v)) || "1".equals(String.valueOf(v)));
            configService.updateByKey(K_ENABLED, en ? "true" : "false");
        }
        reschedule();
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
                        if (!running.get()) {
                            OaSyncService.this.run("sync", "schedule", null);
                        } else {
                            log.info("[oa-sync] scheduled run skipped: previous still running");
                        }
                    } catch (Exception e) {
                        log.error("[oa-sync] scheduled run failed", e);
                    } finally {
                        reschedule();
                    }
                }
            }, delay, TimeUnit.MILLISECONDS);
            log.info("[oa-sync] next scheduled run at {}", next.format(DT));
        } catch (Exception e) {
            log.warn("[oa-sync] reschedule failed: {}", e.getMessage());
        }
    }

    // ================= test / preview / sync =================

    public Map<String, Object> testConnection() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        long t0 = System.currentTimeMillis();
        OaSyncClient client = new OaSyncClient();
        try {
            String[] creds = creds();
            client.login(creds[0], creds[1]);
            List<Map<String, Object>> cats = new ArrayList<Map<String, Object>>();
            for (Source s : SOURCES) {
                List<OaSyncClient.OaDoc> docs = client.listDocs(s.customId, s.dateField, TARGET_YEAR);
                client.probeDocTypes(docs, PROBE_THREADS);
                int pdf = 0, nonPdf = 0;
                String sample = null;
                for (OaSyncClient.OaDoc d : docs) {
                    if ("pdf".equalsIgnoreCase(d.doctype)) { pdf++; if (sample == null) sample = d.title; }
                    else nonPdf++;
                }
                Map<String, Object> cm = new LinkedHashMap<String, Object>();
                cm.put("categoryId", s.categoryId);
                cm.put("name", s.name);
                cm.put("total", docs.size());
                cm.put("pdfCount", pdf);
                cm.put("nonPdfCount", nonPdf);
                cm.put("sampleTitle", sample);
                cats.add(cm);
            }
            out.put("ok", true);
            out.put("message", "OA 登录与三个栏目 2026 年全量访问正常");
            out.put("categories", cats);
        } catch (Exception e) {
            out.put("ok", false);
            out.put("message", safeMsg(e));
            out.put("categories", new ArrayList<Object>());
        } finally {
            client.close();
            out.put("durationMs", System.currentTimeMillis() - t0);
        }
        return out;
    }

    private String[] creds() {
        String u = cfg(K_USERNAME, "").trim();
        String p = crypto.decrypt(cfg(K_PASSWORD, ""));
        if (u.isEmpty() || p.isEmpty()) {
            throw new IllegalStateException("尚未配置 OA 同步账号，请在「同步设置」中填写并保存");
        }
        return new String[]{u, p};
    }

    private static String safeMsg(Throwable e) {
        if (e == null) return "未知错误";
        String m = e.getMessage();
        if (m == null || m.trim().isEmpty()) m = e.getClass().getSimpleName();
        m = m.replaceAll("[\\r\\n]+", " ").trim();
        return m.length() > 300 ? m.substring(0, 300) : m;
    }

    private static String safeMsgMessage(String msg) {
        String m = msg == null ? "未知错误" : msg.replaceAll("[\\r\\n]+", " ").trim();
        if (m.isEmpty()) m = "未知错误";
        return m.length() > 300 ? m.substring(0, 300) : m;
    }

    /** 执行同步/预演；同一时刻只允许一个任务。 */
    public Map<String, Object> run(String mode, String trigger, Long operator) {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("已有同步任务正在执行，请稍后再试");
        }
        return runInternal(mode, trigger, operator);
    }

    /** 后台线程执行同步（接口立即返回，前端轮询运行记录）。 */
    public Map<String, Object> startAsync(String trigger, Long operator) {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("已有同步任务正在执行，请稍后再试");
        }
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    runInternal("sync", trigger == null ? "manual" : trigger, operator);
                } catch (Throwable e) {
                    running.set(false);
                    log.error("[oa-sync] async run failed: {}", safeMsg(e));
                }
            }
        }, "oa-sync-run");
        t.setDaemon(true);
        t.start();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("started", true);
        out.put("message", "同步任务已启动，页面会自动刷新进度");
        return out;
    }

    private Map<String, Object> runInternal(String mode, String trigger, Long operator) {
        boolean preview = "preview".equals(mode);
        OaSyncRun run = new OaSyncRun();
        run.setTriggerType(preview ? "preview" : (trigger == null ? "manual" : trigger));
        run.setMode(preview ? "preview" : "sync");
        run.setStatus("running");
        run.setTotalCount(0); run.setNewCount(0); run.setUpdatedCount(0); run.setAdmittedCount(0);
        run.setPendingCount(0); run.setSkippedCount(0); run.setUnchangedCount(0); run.setFailedCount(0);
        run.setStartedAt(LocalDateTime.now(CN));
        runMapper.insert(run);

        List<Map<String, Object>> details = new ArrayList<Map<String, Object>>();
        int total = 0, created = 0, updated = 0, admitted = 0, pending = 0, skipped = 0, unchanged = 0, failed = 0;
        int nonPdf = 0;
        OaSyncClient client = new OaSyncClient();
        String fatal = null;
        try {
            String[] creds = creds();
            client.login(creds[0], creds[1]);
            Map<String, KbFile> titleIndex = new HashMap<String, KbFile>();
            List<KbFile> existing = fileMapper.selectList(new QueryWrapper<KbFile>()
                    .in("kb_id", OaClassifyService.LABEL_KB.values()));
            for (KbFile f : existing) titleIndex.put(OaTitles.normKey(f.getName()), f);
            boolean autoAll = "all".equals(modeCfg());
            for (Source src : SOURCES) {
                List<OaSyncClient.OaDoc> docs;
                try {
                    docs = client.listDocs(src.customId, src.dateField, TARGET_YEAR);
                } catch (Exception e) {
                    failed++;
                    details.add(detailRow(src, null, null, "来源拉取失败", null, safeMsg(e)));
                    log.warn("[oa-sync] list category {} failed: {}", src.categoryId, safeMsg(e));
                    continue;
                }
                client.probeDocTypes(docs, PROBE_THREADS);
                for (OaSyncClient.OaDoc d : docs) {
                    total++;
                    if (!isBlank(d.probeError)) {
                        failed++;
                        if (preview) details.add(detailRow(src, d, null, "探测正文类型失败", null, safeMsgMessage(d.probeError)));
                        continue;
                    }
                    if (!"pdf".equalsIgnoreCase(d.doctype == null ? "" : d.doctype)) {
                        nonPdf++;
                        if (preview) {
                            Map<String, Object> row = detailRow(src, d, null, "非PDF跳过（" + (d.doctype == null ? "未知" : d.doctype) + "）", null, null);
                            details.add(row);
                        }
                        continue;
                    }
                    String title = d.title == null ? "" : d.title.trim();
                    String core = OaTitles.coreTitle(title);
                    String rel = !isBlank(d.updateTime) ? d.updateTime.trim() : (d.releaseDate == null ? "" : d.releaseDate.trim());
                    OaSyncDoc ex = null;
                    try {
                        ex = docMapper.selectOne(new LambdaQueryWrapper<OaSyncDoc>()
                                .eq(OaSyncDoc::getCategoryId, src.categoryId)
                                .eq(OaSyncDoc::getDocId, d.docId));
                    } catch (Exception ignore) {}
                    boolean seen = ex != null;
                    String oldTitle = seen ? ex.getTitle() : null;
                    String oldRel = seen ? ex.getReleaseTime() : null;
                    String oldSha = seen ? ex.getSha256() : null;
                    boolean changed = !seen || !Objects.equals(oldTitle, title) || !Objects.equals(oldRel, rel);

                    if (preview) {
                        OaClassifyService.Classification cls = classifyService.classifyRule(title, core);
                        boolean inst = OaTitles.isInstitutional(title, core);
                        boolean wouldAuto = autoAll || inst;
                        String action;
                        KbFile sameTitle = titleIndex.get(OaTitles.normKey(core));
                        if (sameTitle != null && (ex == null || ex.getKbFileId() == null || !Objects.equals(ex.getKbFileId(), sameTitle.getId()))) {
                            OaSyncDoc owner = ownerOfKbFile(sameTitle.getId());
                            if (owner != null && !Objects.equals(ex == null ? null : ex.getId(), owner.getId())
                                    && !isNewer(rel, d.docId, owner.getReleaseTime(), owner.getDocId())) {
                                skipped++;
                                action = "同名较旧·跳过（以现有最新为准：docid " + owner.getDocId() + "）";
                            } else if (wouldAuto || (ex != null && ex.getManualKbId() != null)) {
                                updated++;
                                admitted++;
                                action = "同名覆盖·自动入库（替换：" + sameTitle.getName() + "）";
                            } else {
                                updated++;
                                pending++;
                                action = "同名覆盖·待确认（替换：" + sameTitle.getName() + "）";
                            }
                        } else if (!seen) {
                            created++;
                            if (wouldAuto) { admitted++; action = "新增·自动入库"; }
                            else { pending++; action = "新增·待确认"; }
                        } else if (!changed) {
                            if ("failed".equals(ex.getState())) { action = "失败·将重试"; failed++; }
                            else if ("ignored".equals(ex.getState())) { action = "已忽略"; unchanged++; }
                            else { action = "已同步/无变化"; unchanged++; }
                        } else {
                            updated++;
                            if (wouldAuto || ex.getManualKbId() != null) { admitted++; action = "更新·自动入库"; }
                            else { pending++; action = "更新·待确认"; }
                        }
                        Map<String, Object> row = detailRow(src, d, cls, action, ex == null ? null : ex.getState(), null);
                        row.put("coreTitle", core);
                        row.put("releaseTime", rel);
                        row.put("classifyLabel", cls.label);
                        row.put("classifyKbId", cls.kbId);
                        row.put("classifyScore", cls.score);
                        row.put("classifyBasis", cls.basis);
                        details.add(row);
                        continue;
                    }

                    // ---------- sync mode ----------
                    OaSyncDoc doc = ex;
                    LocalDateTime now = LocalDateTime.now(CN);
                    if (doc == null) {
                        doc = new OaSyncDoc();
                        doc.setCategoryId(src.categoryId);
                        doc.setDocId(d.docId);
                        doc.setFirstSeenAt(now);
                    }
                    doc.setTitle(title);
                    doc.setCoreTitle(core);
                    doc.setReleaseTime(rel);
                    doc.setDocType("pdf");
                    doc.setLastSeenAt(now);
                    doc.setLastRunId(run.getId());

                    if (seen && !changed) {
                        // 旧版“同名跳过”记录在改为覆盖策略后需要重新评估一次；其余 skipped/failed 之外保持无变化
                        boolean legacySameTitleSkip = "skipped".equals(doc.getState()) && doc.getErrorMsg() != null
                                && doc.getErrorMsg().contains("知识库已存在同名文档");
                        if (!"failed".equals(doc.getState()) && !legacySameTitleSkip) {
                            if (!"ignored".equals(doc.getState())) unchanged++;
                            safeUpdateDoc(doc);
                            details.add(detailRow(src, d, null, "ignored".equals(doc.getState()) ? "已忽略" : "无变化", doc.getState(), null));
                            continue;
                        }
                    }
                    if (seen && doc.getKbFileId() != null) {
                        KbFile existingFile = fileMapper.selectById(doc.getKbFileId());
                        if (existingFile != null && ("pending".equals(existingFile.getStatus()) || "processing".equals(existingFile.getStatus()))) {
                            unchanged++;
                            safeUpdateDoc(doc);
                            Map<String, Object> row = detailRow(src, d, null, "处理中（稍后自动更新）", doc.getState(), existingFile.getStage());
                            details.add(row);
                            continue;
                        }
                    }
                    try {
                        String params = d.fileDownloadParams;
                        if (isBlank(params)) params = client.downloadParams(d.docId);
                        OaSyncClient.DownloadResult dr = client.download(params);
                        byte[] bytes = dr.bytes;
                        String sha = sha256(bytes);
                        String fid = dr.fileId != null ? dr.fileId : d.fileId;
                        doc.setOaFileId(fid != null ? fid : doc.getOaFileId());
                        doc.setSha256(sha);
                        doc.setSizeBytes((long) bytes.length);

                        // 内容未变（仅标题/时间字段变动）：同步文件名后直接跳过
                        if (seen && oldSha != null && oldSha.equals(sha) && doc.getKbFileId() != null) {
                            KbFile kf = fileMapper.selectById(doc.getKbFileId());
                            if (kf != null && "done".equals(kf.getStatus())) {
                                String newName = fileName(core, doc.getDocId());
                                if (!Objects.equals(kf.getName(), newName)) {
                                    String oldKey = OaTitles.normKey(kf.getName());
                                    kf.setName(newName);
                                    fileMapper.updateById(kf);
                                    if (titleIndex.get(oldKey) != null && Objects.equals(titleIndex.get(oldKey).getId(), kf.getId())) titleIndex.remove(oldKey);
                                    titleIndex.put(OaTitles.normKey(newName), kf);
                                }
                                doc.setState("done");
                                doc.setKbId(kf.getKbId());
                                doc.setErrorMsg(null);
                                safeUpdateDoc(doc);
                                unchanged++;
                                details.add(detailRow(src, d, null, "内容未变", "done", null));
                                continue;
                            }
                        }

                        // 内容级去重（其他已入库文档同 sha）
                        OaSyncDoc dupSha = findShaDuplicate(sha, doc.getId());
                        if (dupSha != null) {
                            doc.setState("skipped");
                            doc.setErrorMsg("内容与已同步文档重复（docid " + dupSha.getDocId() + "）");
                            doc.setLastRunId(run.getId());
                            safeUpdateDoc(doc);
                            skipped++;
                            details.add(detailRow(src, d, null, "跳过·内容重复", "skipped", null));
                            continue;
                        }
                        // 同名处理：知识库已存在同名文档时，以发布日期/更新时间最新的一版为准覆盖旧版
                        String key = OaTitles.normKey(core);
                        KbFile adoptFile = null;
                        KbFile conflict = titleIndex.get(key);
                        if (conflict != null && (doc.getKbFileId() == null || !Objects.equals(conflict.getId(), doc.getKbFileId()))) {
                            OaSyncDoc owner = ownerOfKbFile(conflict.getId());
                            if (owner != null && !Objects.equals(owner.getId(), doc.getId())
                                    && !isNewer(rel, doc.getDocId(), owner.getReleaseTime(), owner.getDocId())) {
                                doc.setState("skipped");
                                doc.setErrorMsg("同名较旧，以知识库现有最新版本为准（docid " + owner.getDocId() + "）");
                                doc.setLastRunId(run.getId());
                                safeUpdateDoc(doc);
                                skipped++;
                                details.add(detailRow(src, d, null, "跳过·同名较旧（以最新为准）", "skipped", null));
                                continue;
                            }
                            adoptFile = conflict;
                        }
                        // 二次查库确认同名（防止索引过期）
                        if (adoptFile == null && doc.getKbFileId() == null) {
                            KbFile sameTitle = findTitleDuplicate(key, null);
                            if (sameTitle != null) {
                                OaSyncDoc owner = ownerOfKbFile(sameTitle.getId());
                                if (owner != null && !Objects.equals(owner.getId(), doc.getId())
                                        && !isNewer(rel, doc.getDocId(), owner.getReleaseTime(), owner.getDocId())) {
                                    doc.setState("skipped");
                                    doc.setErrorMsg("同名较旧，以知识库现有最新版本为准（docid " + owner.getDocId() + "）");
                                    doc.setLastRunId(run.getId());
                                    safeUpdateDoc(doc);
                                    titleIndex.put(key, sameTitle);
                                    skipped++;
                                    details.add(detailRow(src, d, null, "跳过·同名较旧（以最新为准）", "skipped", null));
                                    continue;
                                }
                                adoptFile = sameTitle;
                                titleIndex.put(key, sameTitle);
                            }
                        }

                        boolean manual = doc.getManualKbId() != null;
                        boolean inst = OaTitles.isInstitutional(title, core);
                        boolean auto = autoAll || inst || manual || (seen && doc.getKbId() != null);
                        OaClassifyService.Classification cls = classifyService.classify(title, core, null, false);
                        if (auto && (cls.kbId == null || cls.score < 60)) {
                            String sample = extractSample(bytes);
                            OaClassifyService.Classification merged = classifyService.classify(title, core, sample, true);
                            if (merged != null && merged.kbId != null) cls = merged;
                        }
                        doc.setClassifyLabel(cls.label);
                        doc.setClassifyKbId(cls.kbId);
                        doc.setClassifyScore(cls.score);
                        doc.setClassifyBasis(cls.basis);
                        doc.setClassifyMethod(cls.method);

                        if (!auto) {
                            doc.setState("pending_review");
                            doc.setErrorMsg(null);
                            safeUpdateDoc(doc);
                            pending++;
                            details.add(detailRow(src, d, cls, "待确认", "pending_review", null));
                            continue;
                        }
                        long targetKbId;
                        if (doc.getManualKbId() != null) targetKbId = doc.getManualKbId();
                        else if (cls.kbId != null) targetKbId = cls.kbId;
                        else {
                            cls.label = "服务保障";
                            cls.kbId = 19L;
                            cls.score = 30;
                            cls.method = "rule";
                            cls.basis = "规则未命中，默认归入服务保障";
                            doc.setClassifyLabel(cls.label);
                            doc.setClassifyKbId(19L);
                            doc.setClassifyScore(30);
                            doc.setClassifyMethod("rule");
                            doc.setClassifyBasis(cls.basis);
                            targetKbId = 19L;
                        }
                        String action;
                        if (adoptFile != null) {
                            OaSyncDoc owner = ownerOfKbFile(adoptFile.getId());
                            if (owner != null && !Objects.equals(owner.getId(), doc.getId())) {
                                displaceOwner(owner, doc);
                            }
                            if (doc.getManualKbId() == null) targetKbId = adoptFile.getKbId();
                            if (doc.getKbFileId() != null && !Objects.equals(doc.getKbFileId(), adoptFile.getId())) {
                                KbFile ownOld = fileMapper.selectById(doc.getKbFileId());
                                if (ownOld != null) removeKbFile(ownOld);
                            }
                            doc.setKbFileId(adoptFile.getId());
                            doc.setKbId(targetKbId);
                            action = admitDocument(doc, bytes, core, targetKbId, run.getId(), operator, titleIndex);
                            if (action.indexOf("同名") < 0) action = "同名覆盖（替换旧版）·" + action;
                        } else {
                            action = admitDocument(doc, bytes, core, targetKbId, run.getId(), operator, titleIndex);
                        }
                        if (seen && changed) updated++; else created++;
                        admitted++;
                        details.add(detailRow(src, d, cls, action, "queued", null));
                    } catch (Exception e) {
                        doc.setState("failed");
                        doc.setErrorMsg(safeMsg(e));
                        doc.setLastRunId(run.getId());
                        safeUpdateDoc(doc);
                        failed++;
                        details.add(detailRow(src, d, null, "失败", "failed", safeMsg(e)));
                    }
                }
            }
        } catch (Exception e) {
            fatal = safeMsg(e);
            log.error("[oa-sync] run {} failed: {}", run.getId(), fatal);
        } finally {
            client.close();
            running.set(false);
            LocalDateTime finished = LocalDateTime.now(CN);
            int status = fatal != null ? 2 : (failed > 0 ? 1 : 0);
            run.setStatus(fatal != null ? "failed" : (failed > 0 ? "partial" : "success"));
            run.setTotalCount(total);
            run.setNewCount(created);
            run.setUpdatedCount(updated);
            run.setAdmittedCount(admitted);
            run.setPendingCount(pending);
            run.setSkippedCount(skipped);
            run.setUnchangedCount(unchanged);
            run.setFailedCount(failed);
            String head = preview ? "预演" : "同步";
            String summary = head + "完成：扫描 " + total + " 条（含非PDF " + nonPdf + " 条），新增 " + created
                    + "，更新 " + updated + "，" + (preview ? "预计自动入库 " : "已入队 ") + admitted
                    + "，待确认 " + pending + "，跳过 " + skipped + "，无变化 " + unchanged + "，失败 " + failed
                    + (fatal != null ? "；" + fatal : "");
            if (summary.length() > 1000) summary = summary.substring(0, 1000);
            run.setSummary(summary);
            if (details.size() > MAX_DETAIL_ROWS) details = new ArrayList<Map<String, Object>>(details.subList(0, MAX_DETAIL_ROWS));
            try {
                run.setDetailJson(om.writeValueAsString(details));
            } catch (Exception ignore) {}
            run.setFinishedAt(finished);
            try { runMapper.updateById(run); } catch (Exception e) { log.error("oa sync update run failed", e); }
            log.info("[oa-sync] {} ({}ms)", summary, Duration.between(run.getStartedAt(), finished).toMillis());
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("run", runSummary(run));
        out.put("detail", details);
        return out;
    }

    private Map<String, Object> detailRow(Source src, OaSyncClient.OaDoc d, OaClassifyService.Classification cls,
                                          String action, String state, String error) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("categoryId", src.categoryId);
        row.put("sourceName", src.name);
        if (d != null) {
            row.put("docId", d.docId);
            row.put("title", d.title);
            row.put("releaseTime", !isBlank(d.updateTime) ? d.updateTime : d.releaseDate);
            row.put("doctype", d.doctype);
        }
        if (cls != null) {
            row.put("classifyLabel", cls.label);
            row.put("classifyKbId", cls.kbId);
            row.put("classifyScore", cls.score);
            row.put("classifyBasis", cls.basis);
        }
        row.put("action", action);
        row.put("state", state);
        if (error != null) row.put("error", error);
        return row;
    }

    /** 查询当前占用某个 kb_file 的同步台账记录（可能为空：迁移库文件或尚未同步）。 */
    private OaSyncDoc ownerOfKbFile(Long kbFileId) {
        if (kbFileId == null) return null;
        try {
            List<OaSyncDoc> list = docMapper.selectList(new LambdaQueryWrapper<OaSyncDoc>()
                    .eq(OaSyncDoc::getKbFileId, kbFileId).last("limit 1"));
            return list.isEmpty() ? null : list.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    /** 同名冲突裁决：发布日期/更新时间更新的为准；日期相同则 docid 更大者视为更新。 */
    private static boolean isNewer(String rel, String docId, String otherRel, String otherDocId) {
        String a = rel == null ? "" : rel.trim();
        String b = otherRel == null ? "" : otherRel.trim();
        if (!a.isEmpty() && !b.isEmpty()) {
            int c = a.compareTo(b);
            if (c != 0) return c > 0;
        } else if (!a.isEmpty() && b.isEmpty()) {
            return true;
        } else if (a.isEmpty() && !b.isEmpty()) {
            return false;
        }
        long da = numDocId(docId), db = numDocId(otherDocId);
        if (da != db) return da > db;
        return (docId == null ? "" : docId).compareTo(otherDocId == null ? "" : otherDocId) > 0;
    }

    private static long numDocId(String s) {
        try { return Long.parseLong(s == null ? "" : s.trim()); } catch (Exception e) { return -1L; }
    }

    /** 旧版台账让位：解除 kb_file 占用并标记为被最新版本覆盖。 */
    private void displaceOwner(OaSyncDoc owner, OaSyncDoc newDoc) {
        if (owner == null || Objects.equals(owner.getId(), newDoc.getId())) return;
        String msg = "同名旧版，已由最新文档（docid " + newDoc.getDocId() + "）覆盖";
        try {
            docMapper.update(null, new UpdateWrapper<OaSyncDoc>()
                    .eq("id", owner.getId())
                    .set("kb_file_id", null)
                    .set("kb_id", null)
                    .set("state", "skipped")
                    .set("error_msg", msg)
                    .set("last_run_id", newDoc.getLastRunId())
                    .set("updated_at", LocalDateTime.now(CN)));
        } catch (Exception e) {
            log.warn("[oa-sync] displace owner {} failed: {}", owner.getDocId(), safeMsg(e));
        }
        owner.setKbFileId(null);
        owner.setKbId(null);
        owner.setState("skipped");
        owner.setErrorMsg(msg);
    }

    private OaSyncDoc findShaDuplicate(String sha, Long selfId) {
        List<OaSyncDoc> list = docMapper.selectList(new LambdaQueryWrapper<OaSyncDoc>()
                .eq(OaSyncDoc::getSha256, sha).isNotNull(OaSyncDoc::getKbFileId));
        for (OaSyncDoc d : list) {
            if (selfId != null && selfId.equals(d.getId())) continue;
            if ("done".equals(d.getState()) || "queued".equals(d.getState()) || "processing".equals(d.getState())) return d;
        }
        return null;
    }

    private KbFile findTitleDuplicate(String normKey, Long excludeFileId) {
        if (normKey == null || normKey.isEmpty()) return null;
        List<KbFile> files = fileMapper.selectList(new QueryWrapper<KbFile>()
                .in("kb_id", OaClassifyService.LABEL_KB.values()));
        for (KbFile f : files) {
            if (excludeFileId != null && excludeFileId.equals(f.getId())) continue;
            if (normKey.equals(OaTitles.normKey(f.getName()))) return f;
        }
        return null;
    }

    private String extractSample(byte[] pdfBytes) {
        try {
            String text = extractor.extract(new ByteArrayInputStream(pdfBytes), "pdf");
            if (text == null) return "";
            text = text.replaceAll("\\s+", " ").trim();
            return text.length() > 1600 ? text.substring(0, 1600) : text;
        } catch (Exception e) {
            return "";
        }
    }

    private static String fileName(String core, String docId) {
        String base = OaTitles.safeFileBase(core);
        if (base.isEmpty()) base = "oa-" + docId;
        return base + ".pdf";
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 failed", e);
        }
    }

    private static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }

    private void safeUpdateDoc(OaSyncDoc doc) {
        try {
            if (doc.getId() == null) {
                if (doc.getState() == null) doc.setState("pending_review");
                if (doc.getFirstSeenAt() == null) doc.setFirstSeenAt(LocalDateTime.now(CN));
                docMapper.insert(doc);
            } else {
                docMapper.updateById(doc);
            }
        } catch (Exception e) {
            log.warn("[oa-sync] save doc {} failed: {}", doc.getDocId(), safeMsg(e));
        }
    }

    /**
     * 将已下载的 PDF 落入知识库并排队流水线；返回动作说明。
     * 同库更新复用 kb_file 行（流水线自动重建 chunks）；换库则迁移到目标库。
     */
    private String admitDocument(OaSyncDoc doc, byte[] bytes, String core, Long targetKbId, Long runId,
                                 Long operator, Map<String, KbFile> titleIndex) throws Exception {
        Kb kb = kbMapper.selectById(targetKbId);
        if (kb == null) throw new IllegalStateException("目标知识库不存在：kb " + targetKbId);
        String fname = fileName(core, doc.getDocId());
        KbFile existing = doc.getKbFileId() == null ? null : fileMapper.selectById(doc.getKbFileId());
        String action = existing == null ? "已入队" : "已更新入队";
        KbFile file;
        if (existing != null && !Objects.equals(existing.getKbId(), targetKbId)) {
            // 分类变更：旧库删文件+块，新库新建
            removeKbFile(existing);
            if (titleIndex != null) {
                String oldKey = OaTitles.normKey(existing.getName());
                if (titleIndex.get(oldKey) != null && Objects.equals(titleIndex.get(oldKey).getId(), existing.getId())) titleIndex.remove(oldKey);
            }
            doc.setKbFileId(null);
            existing = null;
            action = "已调整分类并入队";
        }
        if (existing != null) {
            file = existing;
            long oldSize = file.getSizeBytes() == null ? 0L : file.getSizeBytes();
            String oldName = file.getName();
            file.setName(fname);
            file.setExt("pdf");
            file.setSizeBytes((long) bytes.length);
            file.setStatus("pending");
            file.setStage("upload");
            file.setErrorMsg(null);
            file.setChunkCount(0);
            file.setQaCount(0);
            Path oldPath = file.getPath() == null || file.getPath().isEmpty() ? null : Paths.get(file.getPath());
            Path target = oldPath != null && oldPath.toString().toLowerCase().endsWith(".pdf")
                    ? oldPath
                    : Paths.get(STORE_ROOT, String.valueOf(targetKbId), file.getId() + ".pdf");
            Files.createDirectories(target.getParent());
            Files.write(target, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            if (oldPath != null && !oldPath.equals(target)) {
                try { Files.deleteIfExists(oldPath); } catch (Exception ignore) {}
            }
            file.setPath(target.toString());
            fileMapper.updateById(file);
            long delta = (long) bytes.length - oldSize;
            if (delta != 0) {
                long sz = kb.getSizeBytes() == null ? 0L : kb.getSizeBytes();
                kb.setSizeBytes(Math.max(0L, sz + delta));
                kbMapper.updateById(kb);
            }
            if (titleIndex != null) {
                String oldKey = OaTitles.normKey(oldName);
                if (titleIndex.get(oldKey) != null && Objects.equals(titleIndex.get(oldKey).getId(), file.getId())) titleIndex.remove(oldKey);
                titleIndex.put(OaTitles.normKey(fname), file);
            }
        } else {
            file = new KbFile();
            file.setKbId(targetKbId);
            file.setName(fname);
            file.setExt("pdf");
            file.setSizeBytes((long) bytes.length);
            file.setStatus("pending");
            file.setStage("upload");
            file.setChunkCount(0);
            file.setQaCount(0);
            file.setUploadedBy(operator != null ? operator : 1L);
            fileMapper.insert(file);
            Path target = Paths.get(STORE_ROOT, String.valueOf(targetKbId), file.getId() + ".pdf");
            Files.createDirectories(target.getParent());
            Files.write(target, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            file.setPath(target.toString());
            fileMapper.updateById(file);
            kb.setFileCount((kb.getFileCount() == null ? 0 : kb.getFileCount()) + 1);
            kb.setSizeBytes((kb.getSizeBytes() == null ? 0L : kb.getSizeBytes()) + bytes.length);
            kbMapper.updateById(kb);
            if (titleIndex != null) titleIndex.put(OaTitles.normKey(fname), file);
        }
        doc.setState("queued");
        doc.setKbId(targetKbId);
        doc.setKbFileId(file.getId());
        doc.setErrorMsg(null);
        doc.setSyncedAt(null);
        doc.setLastRunId(runId);
        safeUpdateDoc(doc);
        if (doc.getId() != null) {
            try {
                docMapper.update(null, new UpdateWrapper<OaSyncDoc>().eq("id", doc.getId())
                        .set("error_msg", null).set("synced_at", null));
            } catch (Exception ignore) {}
        }
        pipeline.enqueue(file.getId());
        return action;
    }

    private void removeKbFile(KbFile f) {
        if (f == null) return;
        try { chunkMapper.delete(new QueryWrapper<KbChunk>().eq("file_id", f.getId())); } catch (Exception ignore) {}
        try { fileMapper.deleteById(f.getId()); } catch (Exception ignore) {}
        try { if (f.getPath() != null) Files.deleteIfExists(Paths.get(f.getPath())); } catch (Exception ignore) {}
        Kb oldKb = kbMapper.selectById(f.getKbId());
        if (oldKb != null) {
            oldKb.setFileCount(Math.max(0, (oldKb.getFileCount() == null ? 0 : oldKb.getFileCount()) - 1));
            oldKb.setChunkCount(Math.max(0, (oldKb.getChunkCount() == null ? 0 : oldKb.getChunkCount()) - (f.getChunkCount() == null ? 0 : f.getChunkCount())));
            oldKb.setQaCount(Math.max(0, (oldKb.getQaCount() == null ? 0 : oldKb.getQaCount()) - (f.getQaCount() == null ? 0 : f.getQaCount())));
            oldKb.setSizeBytes(Math.max(0L, (oldKb.getSizeBytes() == null ? 0L : oldKb.getSizeBytes()) - (f.getSizeBytes() == null ? 0L : f.getSizeBytes())));
            kbMapper.updateById(oldKb);
            VectorCache.invalidate(f.getKbId());
        }
    }

    // ================= doc list / actions / runs =================

    /** 把 queued/processing 的台账状态与 kb_file 实际状态对齐（done/failed/processing）。 */
    private void refreshStates() {
        try {
            List<OaSyncDoc> active = docMapper.selectList(new LambdaQueryWrapper<OaSyncDoc>()
                    .in(OaSyncDoc::getState, "queued", "processing")
                    .isNotNull(OaSyncDoc::getKbFileId));
            for (OaSyncDoc d : active) {
                KbFile f = fileMapper.selectById(d.getKbFileId());
                if (f == null) continue;
                String ns = "done".equals(f.getStatus()) ? "done"
                        : "failed".equals(f.getStatus()) ? "failed"
                        : "processing".equals(f.getStatus()) ? "processing" : "queued";
                boolean dirty = !ns.equals(d.getState());
                if (dirty) d.setState(ns);
                if ("done".equals(ns) && d.getSyncedAt() == null) { d.setSyncedAt(LocalDateTime.now(CN)); dirty = true; }
                if ("failed".equals(ns) && f.getErrorMsg() != null && !f.getErrorMsg().equals(d.getErrorMsg())) {
                    d.setErrorMsg(f.getErrorMsg()); dirty = true;
                }
                if (dirty) docMapper.updateById(d);
            }
        } catch (Exception e) {
            log.warn("[oa-sync] refresh states failed: {}", e.getMessage());
        }
    }

    public Map<String, Object> docs(int page, int size, String state, String keyword) {
        if (page < 1) page = 1;
        if (size < 1 || size > 100) size = 20;
        refreshStates();
        LambdaQueryWrapper<OaSyncDoc> w = new LambdaQueryWrapper<OaSyncDoc>();
        if (state != null && !state.trim().isEmpty() && !"all".equals(state)) {
            if ("active".equals(state)) w.in(OaSyncDoc::getState, "queued", "processing");
            else w.eq(OaSyncDoc::getState, state.trim());
        }
        if (keyword != null && !keyword.trim().isEmpty()) {
            String k = keyword.trim();
            w.and(q -> q.like(OaSyncDoc::getTitle, k).or().like(OaSyncDoc::getCoreTitle, k).or().like(OaSyncDoc::getDocId, k));
        }
        w.orderByDesc(OaSyncDoc::getLastSeenAt).orderByDesc(OaSyncDoc::getId);
        Page<OaSyncDoc> p = docMapper.selectPage(new Page<OaSyncDoc>(page, size), w);
        Map<Long, String> kbNames = new HashMap<Long, String>();
        for (Kb kb : kbMapper.selectList(null)) kbNames.put(kb.getId(), kb.getName());
        Set<Long> fileIds = new LinkedHashSet<Long>();
        for (OaSyncDoc d : p.getRecords()) if (d.getKbFileId() != null) fileIds.add(d.getKbFileId());
        Map<Long, KbFile> files = new HashMap<Long, KbFile>();
        if (!fileIds.isEmpty()) {
            for (KbFile f : fileMapper.selectList(new QueryWrapper<KbFile>().in("id", fileIds))) files.put(f.getId(), f);
        }
        Map<Integer, String> sourceNames = new HashMap<Integer, String>();
        for (Source s : SOURCES) sourceNames.put(s.categoryId, s.name);
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        for (OaSyncDoc d : p.getRecords()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", d.getId());
            m.put("docId", d.getDocId());
            m.put("categoryId", d.getCategoryId());
            m.put("sourceName", sourceNames.get(d.getCategoryId()));
            m.put("title", d.getTitle());
            m.put("coreTitle", d.getCoreTitle());
            m.put("releaseTime", d.getReleaseTime());
            m.put("docType", d.getDocType());
            m.put("classifyLabel", d.getClassifyLabel());
            m.put("classifyKbId", d.getClassifyKbId());
            m.put("classifyScore", d.getClassifyScore());
            m.put("classifyBasis", d.getClassifyBasis());
            m.put("classifyMethod", d.getClassifyMethod());
            m.put("state", d.getState());
            m.put("kbId", d.getKbId());
            m.put("kbName", d.getKbId() == null ? null : kbNames.get(d.getKbId()));
            m.put("manualKbId", d.getManualKbId());
            m.put("kbFileId", d.getKbFileId());
            m.put("sizeBytes", d.getSizeBytes());
            m.put("errorMsg", d.getErrorMsg());
            m.put("firstSeenAt", d.getFirstSeenAt() == null ? null : d.getFirstSeenAt().format(DT));
            m.put("lastSeenAt", d.getLastSeenAt() == null ? null : d.getLastSeenAt().format(DT));
            m.put("syncedAt", d.getSyncedAt() == null ? null : d.getSyncedAt().format(DT));
            KbFile f = d.getKbFileId() == null ? null : files.get(d.getKbFileId());
            if (f != null) {
                m.put("fileStatus", f.getStatus());
                m.put("fileStage", f.getStage());
                m.put("fileError", f.getErrorMsg());
                m.put("chunkCount", f.getChunkCount());
                m.put("qaCount", f.getQaCount());
                m.put("fileName", f.getName());
            }
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("total", p.getTotal());
        out.put("page", page);
        out.put("size", size);
        out.put("items", items);
        return out;
    }

    /** 人工确认入库 / 调整分类：按目标知识库下载最新正文并入库（会校验同名/重复）。 */
    public Map<String, Object> admitManually(Long docRowId, Long targetKbId, Long operator) {
        OaSyncDoc doc = docMapper.selectById(docRowId);
        if (doc == null) throw new IllegalArgumentException("文档记录不存在");
        if (targetKbId == null) throw new IllegalArgumentException("请选择目标知识库");
        if (kbMapper.selectById(targetKbId) == null) throw new IllegalArgumentException("目标知识库不存在");
        if ("queued".equals(doc.getState()) || "processing".equals(doc.getState())) {
            throw new IllegalStateException("该文档正在处理中，请稍后再试");
        }
        String core = isBlank(doc.getCoreTitle()) ? OaTitles.coreTitle(doc.getTitle()) : doc.getCoreTitle();
        OaSyncClient client = new OaSyncClient();
        try {
            String[] creds = creds();
            client.login(creds[0], creds[1]);
            String params = client.downloadParams(doc.getDocId());
            OaSyncClient.DownloadResult dr = client.download(params);
            String sha = sha256(dr.bytes);
            OaSyncDoc dupSha = findShaDuplicate(sha, doc.getId());
            if (dupSha != null) throw new IllegalStateException("内容与已同步文档重复（docid " + dupSha.getDocId() + "）");
            KbFile conflict = findTitleDuplicate(OaTitles.normKey(core), doc.getKbFileId());
            if (conflict != null) {
                OaSyncDoc owner = ownerOfKbFile(conflict.getId());
                if (owner != null && !Objects.equals(owner.getId(), doc.getId())
                        && !isNewer(doc.getReleaseTime(), doc.getDocId(), owner.getReleaseTime(), owner.getDocId())) {
                    throw new IllegalStateException("知识库已存在更新的同名文档（docid " + owner.getDocId() + "），以最新为准");
                }
                if (owner != null && !Objects.equals(owner.getId(), doc.getId())) displaceOwner(owner, doc);
                if (doc.getKbFileId() != null && !Objects.equals(doc.getKbFileId(), conflict.getId())) {
                    KbFile ownOld = fileMapper.selectById(doc.getKbFileId());
                    if (ownOld != null) removeKbFile(ownOld);
                }
                doc.setKbFileId(conflict.getId());
            }
            doc.setOaFileId(dr.fileId != null ? dr.fileId : doc.getOaFileId());
            doc.setSha256(sha);
            doc.setSizeBytes((long) dr.bytes.length);
            doc.setManualKbId(targetKbId);
            doc.setLastSeenAt(LocalDateTime.now(CN));
            if (isBlank(doc.getCoreTitle())) doc.setCoreTitle(core);
            Map<String, KbFile> titleIndex = new HashMap<String, KbFile>();
            admitDocument(doc, dr.bytes, core, targetKbId, null, operator, titleIndex);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", true);
            out.put("message", "已提交入库，后台生成问答与向量");
            return out;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("OA 下载失败：" + safeMsg(e), e);
        } finally {
            client.close();
        }
    }

    public void ignoreDoc(Long id) {
        OaSyncDoc doc = docMapper.selectById(id);
        if (doc == null) throw new IllegalArgumentException("文档记录不存在");
        if ("done".equals(doc.getState()) || "queued".equals(doc.getState()) || "processing".equals(doc.getState())) {
            throw new IllegalStateException("已入库/处理中的文档不能忽略");
        }
        doc.setState("ignored");
        doc.setErrorMsg(null);
        docMapper.updateById(doc);
    }

    public void retryDoc(Long id, Long operator) {
        OaSyncDoc doc = docMapper.selectById(id);
        if (doc == null) throw new IllegalArgumentException("文档记录不存在");
        if (doc.getKbFileId() != null) {
            KbFile f = fileMapper.selectById(doc.getKbFileId());
            if (f != null) {
                if ("pending".equals(f.getStatus()) || "processing".equals(f.getStatus())) {
                    throw new IllegalStateException("该文档正在处理中，请稍候");
                }
                f.setStatus("pending");
                f.setStage("upload");
                f.setErrorMsg(null);
                fileMapper.updateById(f);
                doc.setState("queued");
                doc.setErrorMsg(null);
                docMapper.updateById(doc);
                pipeline.enqueue(f.getId());
                return;
            }
        }
        Long target = doc.getManualKbId() != null ? doc.getManualKbId() : doc.getKbId();
        if (target == null) {
            OaClassifyService.Classification cls = doc.getClassifyKbId() != null ? null : classifyService.classifyRule(doc.getTitle(), doc.getCoreTitle());
            if (doc.getClassifyKbId() != null) target = doc.getClassifyKbId();
            else if (cls != null && cls.kbId != null) target = cls.kbId;
            else target = 19L;
        }
        admitManually(id, target, operator);
    }

    public List<Map<String, Object>> runs() {
        List<OaSyncRun> list = runMapper.selectList(new QueryWrapper<OaSyncRun>().orderByDesc("id").last("LIMIT 30"));
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (OaSyncRun r : list) out.add(runSummary(r));
        return out;
    }

    public Map<String, Object> runDetail(Long id) {
        OaSyncRun r = runMapper.selectById(id);
        if (r == null) throw new IllegalArgumentException("运行记录不存在");
        Map<String, Object> out = runSummary(r);
        List<Object> detail = new ArrayList<Object>();
        if (r.getDetailJson() != null && !r.getDetailJson().isEmpty()) {
            try {
                JsonNode n = om.readTree(r.getDetailJson());
                if (n.isArray()) for (JsonNode x : n) detail.add(om.convertValue(x, Map.class));
            } catch (Exception ignore) {}
        }
        out.put("detail", detail);
        return out;
    }

    private Map<String, Object> runSummary(OaSyncRun r) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", r.getId());
        m.put("triggerType", r.getTriggerType());
        m.put("mode", r.getMode());
        m.put("status", r.getStatus());
        m.put("totalCount", r.getTotalCount());
        m.put("newCount", r.getNewCount());
        m.put("updatedCount", r.getUpdatedCount());
        m.put("admittedCount", r.getAdmittedCount());
        m.put("pendingCount", r.getPendingCount());
        m.put("skippedCount", r.getSkippedCount());
        m.put("unchangedCount", r.getUnchangedCount());
        m.put("failedCount", r.getFailedCount());
        m.put("summary", r.getSummary());
        m.put("startedAt", r.getStartedAt() == null ? null : r.getStartedAt().format(DT));
        m.put("finishedAt", r.getFinishedAt() == null ? null : r.getFinishedAt().format(DT));
        return m;
    }
}
