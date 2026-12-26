package com.wxut.agentplaza.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.SensitiveWord;
import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.entity.SysLoginLog;
import com.wxut.agentplaza.mapper.SensitiveWordMapper;
import com.wxut.agentplaza.mapper.SysLoginLogMapper;
import com.wxut.agentplaza.service.SysConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 管理后台·运维控制台：服务健康、采集任务、登录日志、敏感词。
 * 仅 ROLE_ADMIN 可访问（方法级鉴权）。
 */
@Tag(name = "管理后台·运维")
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminConsoleController {

    private final SysConfigService configService;
    private final SysLoginLogMapper loginLogMapper;
    private final SensitiveWordMapper sensitiveWordMapper;
    private final javax.sql.DataSource dataSource;

    private static final String STATE_FILE = "/opt/gateway/.employment_scraper_state";
    private static final String SCRAPER_LOG = "/var/log/employment-scraper.log";

    private String cfg(String key) {
        try {
            SysConfig c = configService.getByKey(key);
            return c == null || c.getConfigValue() == null ? "" : c.getConfigValue().trim();
        } catch (Exception e) {
            return "";
        }
    }

    // ================= 服务健康 =================

    @GetMapping("/health")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "依赖服务健康探测（TCP 可达性）")
    public Result<List<Map<String, Object>>> health() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        probe(out, "大模型服务", cfg("llm.base_url"));
        probe(out, "知识库·嵌入模型", cfg("kb.embed_base_url"));
        probe(out, "知识库·重排模型", cfg("kb.rerank_base_url"));
        probe(out, "文档解析服务（一体机）", cfg("pdf.parse_url"));
        probe(out, "就业数仓（PostgreSQL）", cfg("employment.warehouse.url"));
        probe(out, "数据标注平台", cfg("labelstudio.base_url"));
        // MCP 网关（锡锡导员多实例）：默认 49 主机合体实例 8550
        String mcp = cfg("health.mcp_url");
        probe(out, "MCP 工具网关", mcp.isEmpty() ? "http://210.28.144.49:8550" : mcp);
        return Result.success(out);
    }

    private void probe(List<Map<String, Object>> out, String name, String url) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("name", name);
        m.put("url", url);
        if (url == null || url.isEmpty()) {
            m.put("online", false);
            m.put("detail", "未配置");
            out.add(m);
            return;
        }
        String host;
        int port;
        try {
            String u = url.replaceFirst("^jdbc:", "");
            URI uri = URI.create(u);
            host = uri.getHost();
            port = uri.getPort();
            if (port <= 0) port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        } catch (Exception e) {
            m.put("online", false);
            m.put("detail", "地址解析失败");
            out.add(m);
            return;
        }
        long t0 = System.currentTimeMillis();
        boolean ok = false;
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), 1500);
            ok = true;
        } catch (Exception e) {
            ok = false;
        } finally {
            if (s != null) try { s.close(); } catch (Exception ignore) { }
        }
        m.put("online", ok);
        m.put("detail", (host == null ? "" : host) + ":" + port);
        m.put("ms", System.currentTimeMillis() - t0);
        out.add(m);
    }

    // ================= 采集任务 =================

    private static final String CRON_SCRIPT_EMP = "employment_scraper.py";
    private static final String CRON_SCRIPT_IND = "industry_scraper.py";

    private String crontabList() throws Exception {
        ProcessBuilder pb = new ProcessBuilder("/usr/bin/crontab", "-l");
        pb.redirectErrorStream(true);
        Process p = pb.start();
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
        p.waitFor(5, TimeUnit.SECONDS);
        return sb.toString();
    }

    /** 从真实 crontab 读取某脚本的 5 段时间表达式（无则返回空串） */
    private String cronFor(String script) {
        try {
            for (String line : crontabList().split("\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#") || !t.contains(script)) continue;
                String[] parts = t.split("\\s+");
                if (parts.length >= 5) return String.join(" ", Arrays.copyOf(parts, 5));
            }
        } catch (Exception ignore) { }
        return "";
    }

    private static String normCron(String expr) {
        if (expr == null) return null;
        String e = expr.trim().replaceAll("\\s+", " ");
        String[] parts = e.split(" ");
        if (parts.length != 5) return null;
        for (String p : parts) if (!p.matches("[0-9*/,-]+")) return null;
        return e;
    }

    /** 重写 crontab 中对应脚本行，其余行原样保留 */
    private void cronSave(String script, String expr) throws Exception {
        StringBuilder sb = new StringBuilder();
        boolean hit = false;
        for (String line : crontabList().split("\n", -1)) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("#") && t.contains(script)) {
                String rest = t.replaceFirst("^(\\S+\\s+){5}", "");
                sb.append(expr).append(' ').append(rest).append('\n');
                hit = true;
                continue;
            }
            sb.append(line).append('\n');
        }
        if (!hit) throw new IllegalStateException("未找到 " + script + " 的定时任务行");
        ProcessBuilder pb = new ProcessBuilder("/usr/bin/crontab", "-");
        Process p = pb.start();
        try (Writer w = new OutputStreamWriter(p.getOutputStream(), "UTF-8")) { w.write(sb.toString()); }
        p.waitFor(10, TimeUnit.SECONDS);
        if (p.exitValue() != 0) throw new IllegalStateException("crontab 写入失败");
    }

    @GetMapping("/jobs/cron")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "读取两个采集器的真实定时表达式")
    public Result<Map<String, Object>> cronConfig() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("employment", cronFor(CRON_SCRIPT_EMP));
        out.put("industry", cronFor(CRON_SCRIPT_IND));
        return Result.success(out);
    }

    @PostMapping("/jobs/cron")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "修改采集器定时表达式（写 186 crontab）")
    public Result<String> saveCron(@RequestBody Map<String, String> body) {
        String task = body == null ? "" : body.get("task");
        boolean emp = "employment".equals(task);
        boolean ind = "industry".equals(task);
        if (!emp && !ind) return Result.error("未知任务");
        String expr = normCron(body.get("expr"));
        if (expr == null) return Result.error("Cron 需为 5 段：分 时 日 月 周（只支持数字与 * / , -）");
        String minute = expr.split(" ")[0];
        if ("*".equals(minute) || "*/1".equals(minute)) return Result.error("频率过快：最短间隔请不小于 5 分钟");
        try {
            cronSave(emp ? CRON_SCRIPT_EMP : CRON_SCRIPT_IND, expr);
            return Result.success(cronFor(emp ? CRON_SCRIPT_EMP : CRON_SCRIPT_IND));
        } catch (Exception e) {
            return Result.error("保存失败：" + e.getMessage());
        }
    }

    @GetMapping("/jobs")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "定时采集任务状态（就业采集器）")
    public Result<Map<String, Object>> jobs() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("name", "就业采集器（江苏 91job / 高校人才网）");
        String cronEmp = cronFor(CRON_SCRIPT_EMP);
        out.put("cron", cronEmp.isEmpty() ? "未配置" : cronEmp + "（186 本机）");
        out.put("cronExpr", cronEmp);
        // 状态文件
        Map<String, Object> state = new LinkedHashMap<String, Object>();
        try {
            String s = readFileTrim(STATE_FILE);
            state.put("raw", s);
            // 简易解析 page / cooldown_until
            int pi = s.indexOf("\"page\"");
            if (pi >= 0) {
                int c = s.indexOf(':', pi);
                int e = c + 1;
                while (e < s.length() && (Character.isDigit(s.charAt(e)) || s.charAt(e) == ' ')) e++;
                state.put("page", Integer.parseInt(s.substring(c + 1, e).trim()));
            }
            int ci = s.indexOf("cooldown_until");
            if (ci >= 0) {
                int c = s.indexOf(':', ci);
                int e = c + 1;
                while (e < s.length() && (Character.isDigit(s.charAt(e)) || s.charAt(e) == '.')) e++;
                double ts = Double.parseDouble(s.substring(c + 1, e).trim());
                long now = System.currentTimeMillis() / 1000L;
                state.put("cooldownSec", Math.max(0, (long) (ts - now)));
            }
        } catch (Exception e) {
            state.put("raw", "(读取失败: " + e.getMessage() + ")");
        }
        out.put("state", state);
        // 日志尾部
        List<String> tail = new ArrayList<String>();
        try {
            List<String> lines = readTail(SCRAPER_LOG, 12);
            tail.addAll(lines);
        } catch (Exception e) {
            tail.add("(日志读取失败: " + e.getMessage() + ")");
        }
        out.put("logTail", tail);
        // 岗位库统计（MySQL agent_plaza: job_post）——供后台「系统设置 → 数据抓取」展示
        Map<String, Object> stats = new LinkedHashMap<String, Object>();
        try (Connection c = dataSource.getConnection()) {
            stats.put("total", longOf(c, "SELECT COUNT(*) FROM job_post"));
            stats.put("activeTotal", longOf(c, "SELECT COUNT(*) FROM job_post WHERE status='active'"));
            stats.put("todayNew", longOf(c, "SELECT COUNT(*) FROM job_post WHERE DATE(fetched_at)=CURDATE()"));
            stats.put("lastFetchedAt", strOf(c, "SELECT DATE_FORMAT(MAX(fetched_at),'%Y-%m-%d %H:%i') FROM job_post"));
            List<Map<String, Object>> by = new ArrayList<Map<String, Object>>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT source, COUNT(*) n FROM job_post WHERE status='active' GROUP BY source ORDER BY n DESC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<String, Object>();
                    m.put("source", rs.getString(1));
                    m.put("n", rs.getLong(2));
                    by.add(m);
                }
            }
            stats.put("bySource", by);
        } catch (Exception e) {
            stats.put("error", e.getMessage());
        }
        out.put("stats", stats);
        return Result.success(out);
    }

    /** 就业岗位分页列表（admin）：支持 关键词 / 来源 / 状态 过滤，按入库倒序 */
    @GetMapping("/jobs/employment/list")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "就业岗位抓取数据列表")
    public Result<Map<String, Object>> employmentList(@RequestParam(defaultValue = "1") int page,
                                                      @RequestParam(defaultValue = "20") int size,
                                                      @RequestParam(required = false) String q,
                                                      @RequestParam(required = false) String source,
                                                      @RequestParam(required = false) String status) {
        int p = Math.max(1, page);
        int s = Math.min(50, Math.max(1, size));
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<Object>();
        if (source != null && !source.trim().isEmpty()) { where.append(" AND source=?"); args.add(source.trim()); }
        if (status != null && !status.trim().isEmpty()) { where.append(" AND status=?"); args.add(status.trim()); }
        if (q != null && !q.trim().isEmpty()) {
            where.append(" AND (title LIKE ? OR company LIKE ?)");
            String like = "%" + q.trim() + "%";
            args.add(like);
            args.add(like);
        }
        try (Connection c = dataSource.getConnection()) {
            long total = countOf(c, "SELECT COUNT(*) FROM job_post" + where, args);
            List<Map<String, Object>> records = new ArrayList<Map<String, Object>>();
            String sql = "SELECT id, source, title, company, city, salary_text AS salaryText, edu_req AS eduReq,"
                    + " hire_count AS hireCount, publish_date AS publishDate,"
                    + " DATE_FORMAT(fetched_at,'%Y-%m-%d %H:%i') AS fetchedAt, status, url"
                    + " FROM job_post" + where + " ORDER BY id DESC LIMIT ? OFFSET ?";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                int i = 1;
                for (Object a : args) ps.setObject(i++, a);
                ps.setInt(i++, s);
                ps.setInt(i, (p - 1) * s);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<String, Object>();
                        m.put("id", rs.getLong("id"));
                        m.put("source", rs.getString("source"));
                        m.put("title", rs.getString("title"));
                        m.put("company", rs.getString("company"));
                        m.put("city", rs.getString("city"));
                        m.put("salaryText", rs.getString("salaryText"));
                        m.put("eduReq", rs.getString("eduReq"));
                        m.put("hireCount", rs.getObject("hireCount"));
                        m.put("publishDate", rs.getString("publishDate"));
                        m.put("fetchedAt", rs.getString("fetchedAt"));
                        m.put("status", rs.getString("status"));
                        m.put("url", rs.getString("url"));
                        records.add(m);
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("records", records);
            out.put("total", total);
            out.put("page", p);
            out.put("size", s);
            return Result.success(out);
        } catch (Exception e) {
            return Result.error("岗位查询失败：" + e.getMessage());
        }
    }

    @PostMapping("/jobs/employment/run")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "手动触发一轮就业采集")
    public Result<String> runEmployment() {
        try {
            ProcessBuilder pb = new ProcessBuilder("bash", "-lc",
                    "cd /opt/gateway && nohup ./venv/bin/python employment_scraper.py >> /var/log/employment-scraper.log 2>&1 &");
            pb.start();
            return Result.success("已触发采集（后台运行，约 1-3 分钟后看日志）");
        } catch (Exception e) {
            return Result.error("触发失败：" + e.getMessage());
        }
    }

    @GetMapping("/industry")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "行业资讯采集器状态")
    public Result<Map<String, Object>> industryJobs() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("name", "行业资讯采集器（P0 四域）");
        String cronInd = cronFor(CRON_SCRIPT_IND);
        out.put("cron", cronInd.isEmpty() ? "未配置" : cronInd + "（186 本机）");
        out.put("cronExpr", cronInd);
        List<String> tail = new ArrayList<String>();
        try {
            tail.addAll(readTail("/var/log/industry-scraper.log", 12));
        } catch (Exception e) {
            tail.add("(日志读取失败: " + e.getMessage() + ")");
        }
        out.put("logTail", tail);
        return Result.success(out);
    }

    @PostMapping("/industry/run")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "手动触发一轮行业资讯采集")
    public Result<String> runIndustry() {
        try {
            ProcessBuilder pb = new ProcessBuilder("bash", "-lc",
                    "cd /opt/gateway && nohup ./venv/bin/python industry_scraper.py >> /var/log/industry-scraper.log 2>&1 &");
            pb.start();
            return Result.success("已触发采集（后台运行，约 2-5 分钟后看日志）");
        } catch (Exception e) {
            return Result.error("触发失败：" + e.getMessage());
        }
    }

    private static long longOf(Connection c, String sql) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private static String strOf(Connection c, String sql) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static long countOf(Connection c, String sql, List<Object> args) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            int i = 1;
            for (Object a : args) ps.setObject(i++, a);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static String readFileTrim(String path) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new FileReader(path));
        String line;
        while ((line = r.readLine()) != null) sb.append(line);
        r.close();
        return sb.toString();
    }

    private static List<String> readTail(String path, int n) throws Exception {
        LinkedList<String> q = new LinkedList<String>();
        BufferedReader r = new BufferedReader(new FileReader(path));
        String line;
        while ((line = r.readLine()) != null) {
            q.addLast(line);
            if (q.size() > n) q.removeFirst();
        }
        r.close();
        return q;
    }

    // ================= 登录日志 =================

    @GetMapping("/login-logs")
    @PreAuthorize("@authz.has('admin.log')")
    @Operation(summary = "登录日志分页")
    public Result<PageResult<SysLoginLog>> loginLogs(@RequestParam(defaultValue = "1") long page,
                                                     @RequestParam(defaultValue = "20") long size,
                                                     @RequestParam(required = false) String keyword,
                                                     @RequestParam(required = false) String success) {
        QueryWrapper<SysLoginLog> w = new QueryWrapper<SysLoginLog>();
        if (keyword != null && !keyword.trim().isEmpty()) {
            w.and(x -> x.like("username", keyword.trim()).or().like("nickname", keyword.trim()).or().like("ip", keyword.trim()));
        }
        if ("1".equals(success)) w.eq("success", 1);
        else if ("0".equals(success)) w.eq("success", 0);
        w.orderByDesc("id");
        Page<SysLoginLog> p = loginLogMapper.selectPage(new Page<SysLoginLog>(page, size), w);
        return Result.success(PageResult.of(p));
    }

    // ================= 敏感词 =================

    @GetMapping("/sensitive-words")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "敏感词列表")
    public Result<List<SensitiveWord>> words(@RequestParam(required = false) String keyword) {
        QueryWrapper<SensitiveWord> w = new QueryWrapper<SensitiveWord>();
        if (keyword != null && !keyword.trim().isEmpty()) w.like("word", keyword.trim());
        w.orderByDesc("id");
        return Result.success(sensitiveWordMapper.selectList(w));
    }

    @PostMapping("/sensitive-words")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "新增敏感词")
    public Result<Void> addWord(@RequestBody Map<String, Object> body) {
        String word = body.get("word") == null ? "" : String.valueOf(body.get("word")).trim();
        if (word.isEmpty()) return Result.error(400, "敏感词不能为空");
        if (word.length() > 64) return Result.error(400, "敏感词过长");
        Long exist = sensitiveWordMapper.selectCount(new QueryWrapper<SensitiveWord>().eq("word", word));
        if (exist != null && exist > 0) return Result.error(400, "该词已存在");
        SensitiveWord s = new SensitiveWord();
        s.setWord(word);
        s.setCategory(body.get("category") == null ? null : String.valueOf(body.get("category")));
        s.setEnabled(1);
        s.setCreateTime(LocalDateTime.now());
        sensitiveWordMapper.insert(s);
        return Result.success();
    }

    @PutMapping("/sensitive-words/{id}")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "编辑敏感词（启停/分类）")
    public Result<Void> editWord(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        SensitiveWord s = sensitiveWordMapper.selectById(id);
        if (s == null) return Result.error(404, "敏感词不存在");
        if (body.get("enabled") != null) s.setEnabled(Integer.parseInt(String.valueOf(body.get("enabled"))) == 1 ? 1 : 0);
        if (body.get("category") != null) s.setCategory(String.valueOf(body.get("category")));
        sensitiveWordMapper.updateById(s);
        return Result.success();
    }

    @DeleteMapping("/sensitive-words/{id}")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "删除敏感词")
    public Result<Void> delWord(@PathVariable Long id) {
        sensitiveWordMapper.deleteById(id);
        return Result.success();
    }

    @PostMapping("/sensitive-words/check")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "文本命中检测")
    public Result<Map<String, Object>> checkWord(@RequestBody Map<String, Object> body) {
        String text = body.get("text") == null ? "" : String.valueOf(body.get("text"));
        List<SensitiveWord> all = sensitiveWordMapper.selectList(new QueryWrapper<SensitiveWord>().eq("enabled", 1));
        List<String> hits = new ArrayList<String>();
        for (SensitiveWord s : all) {
            if (s.getWord() != null && !s.getWord().isEmpty() && text.contains(s.getWord())) hits.add(s.getWord());
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("hit", !hits.isEmpty());
        out.put("words", hits);
        return Result.success(out);
    }
}
