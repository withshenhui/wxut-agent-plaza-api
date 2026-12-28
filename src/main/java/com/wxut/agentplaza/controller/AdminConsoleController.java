package com.wxut.agentplaza.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.Agent;
import com.wxut.agentplaza.entity.AgentTag;
import com.wxut.agentplaza.entity.CapItem;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.Model;
import com.wxut.agentplaza.entity.SensitiveWord;
import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.entity.SysLoginLog;
import com.wxut.agentplaza.entity.SysOperationLog;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.AgentMapper;
import com.wxut.agentplaza.mapper.AgentTagMapper;
import com.wxut.agentplaza.mapper.CapItemMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.ModelMapper;
import com.wxut.agentplaza.mapper.SensitiveWordMapper;
import com.wxut.agentplaza.mapper.SysLoginLogMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.SysOperationLogService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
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
    private final AgentMapper agentMapper;
    private final AgentTagMapper agentTagMapper;
    private final ModelMapper modelMapper;
    private final SysUserMapper sysUserMapper;
    private final KbMapper kbMapper;
    private final CapItemMapper capItemMapper;
    private final SysOperationLogService opLogService;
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

    // ================= 全局搜索 =================

    private static final int SEARCH_LIMIT = 5;

    private Map<String, Object> hit(String type, Object id, String title, String sub) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("type", type);
        m.put("id", id);
        m.put("title", title == null ? "" : title);
        m.put("sub", sub == null ? "" : sub);
        return m;
    }

    private void take(List<Map<String, Object>> out, String type, List<Map<String, Object>> src) {
        for (int i = 0; i < src.size() && out.size() < SEARCH_LIMIT; i++) out.add(src.get(i));
    }

    @GetMapping("/search")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "全局搜索：智能体/模型/用户/知识库/敏感词/能力条目（每类前 5 条）")
    public Result<List<Map<String, Object>>> search(@RequestParam("q") String q) {
        String kw = q == null ? "" : q.trim();
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (kw.isEmpty()) return Result.success(out);
        String like = "%" + kw + "%";
        try {
            List<Agent> agents = agentMapper.selectList(new QueryWrapper<Agent>()
                    .and(w -> w.like("name", kw).or().like("description", kw))
                    .orderByDesc("id").last("limit " + SEARCH_LIMIT));
            List<Map<String, Object>> part = new ArrayList<Map<String, Object>>();
            for (Agent a : agents) part.add(hit("agent", a.getId(), a.getName(), a.getDescription()));
            take(out, "agent", part);
        } catch (Exception ignore) { }
        try {
            List<Model> models = modelMapper.selectList(new QueryWrapper<Model>()
                    .and(w -> w.like("name", kw).or().like("provider", kw).or().like("description", kw))
                    .orderByDesc("id").last("limit " + SEARCH_LIMIT));
            List<Map<String, Object>> part = new ArrayList<Map<String, Object>>();
            for (Model m : models) part.add(hit("model", m.getId(), m.getName(), m.getProvider()));
            take(out, "model", part);
        } catch (Exception ignore) { }
        try {
            List<SysUser> users = sysUserMapper.selectList(new QueryWrapper<SysUser>()
                    .and(w -> w.like("username", kw).or().like("nickname", kw).or().like("email", kw))
                    .orderByDesc("id").last("limit " + SEARCH_LIMIT));
            List<Map<String, Object>> part = new ArrayList<Map<String, Object>>();
            for (SysUser u : users) part.add(hit("user", u.getId(), u.getNickname() == null || u.getNickname().isEmpty() ? u.getUsername() : u.getNickname() + "（" + u.getUsername() + "）", "角色 " + u.getRole()));
            take(out, "user", part);
        } catch (Exception ignore) { }
        try {
            List<Kb> kbs = kbMapper.selectList(new QueryWrapper<Kb>()
                    .and(w -> w.like("name", kw).or().like("description", kw))
                    .orderByDesc("id").last("limit " + SEARCH_LIMIT));
            List<Map<String, Object>> part = new ArrayList<Map<String, Object>>();
            for (Kb k : kbs) part.add(hit("kb", k.getId(), k.getName(), k.getVisibility()));
            take(out, "kb", part);
        } catch (Exception ignore) { }
        try {
            List<SensitiveWord> words = sensitiveWordMapper.selectList(new QueryWrapper<SensitiveWord>()
                    .like("word", kw).orderByDesc("id").last("limit " + SEARCH_LIMIT));
            List<Map<String, Object>> part = new ArrayList<Map<String, Object>>();
            for (SensitiveWord s : words) part.add(hit("sensitive", s.getId(), s.getWord(), s.getCategory()));
            take(out, "sensitive", part);
        } catch (Exception ignore) { }
        try {
            List<CapItem> caps = capItemMapper.selectList(new QueryWrapper<CapItem>()
                    .and(w -> w.like("name", kw).or().like("tagline", kw).or().like("description", kw))
                    .orderByDesc("updated_at").last("limit " + SEARCH_LIMIT));
            List<Map<String, Object>> part = new ArrayList<Map<String, Object>>();
            for (CapItem c : caps) part.add(hit("cap", c.getId(), c.getName(), c.getTagline()));
            take(out, "cap", part);
        } catch (Exception ignore) { }
        return Result.success(out);
    }

    // ================= 批量操作 =================

    private String usernameOf(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return "";
        try { return String.valueOf(auth.getPrincipal()); } catch (Exception e) { return ""; }
    }

    private void logOp(Authentication auth, String operation, String detail) {
        try {
            SysOperationLog l = new SysOperationLog();
            l.setUsername(usernameOf(auth));
            l.setOperation("批量操作 · " + operation);
            l.setMethod("ADMIN-BATCH");
            l.setParams(detail);
            l.setCreateTime(LocalDateTime.now());
            opLogService.save(l);
        } catch (Exception ignore) { }
    }

    private String me(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) return "";
        Object p = auth.getPrincipal();
        // JWT 过滤器的 principal 是用户 ID：查库换 username 后再与账号比对
        try {
            Long uid = Long.parseLong(String.valueOf(p));
            SysUser u = sysUserMapper.selectById(uid);
            if (u != null && u.getUsername() != null && !u.getUsername().isEmpty()) return u.getUsername();
        } catch (NumberFormatException ignore) { }
        return String.valueOf(p);
    }

    @PostMapping("/batch/agents")
    @PreAuthorize("@authz.has('admin.agent')")
    @Operation(summary = "智能体批量操作：enable/disable/recommend/unrecommend/delete")
    public Result<Map<String, Object>> batchAgents(@RequestBody Map<String, Object> body, Authentication auth) {
        List<Long> ids = idList(body.get("ids"));
        String action = str(body.get("action"));
        if (ids.isEmpty() || action.isEmpty()) return Result.error(400, "缺少 ids 或 action");
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        int affected = 0;
        if ("enable".equals(action) || "disable".equals(action)) {
            Agent patch = new Agent();
            patch.setStatus("enable".equals(action) ? 1 : 0);
            affected = agentMapper.update(patch, new QueryWrapper<Agent>().in("id", ids));
        } else if ("recommend".equals(action) || "unrecommend".equals(action)) {
            Agent patch = new Agent();
            patch.setIsRecommended("recommend".equals(action) ? 1 : 0);
            affected = agentMapper.update(patch, new QueryWrapper<Agent>().in("id", ids));
        } else if ("delete".equals(action)) {
            for (Long id : ids) {
                agentTagMapper.delete(new QueryWrapper<AgentTag>().eq("agent_id", id));
            }
            affected = agentMapper.deleteBatchIds(ids);
        } else {
            return Result.error(400, "不支持的操作：" + action);
        }
        logOp(auth, "智能体", action + " " + ids.size() + " 个（成功 " + affected + "）：ids=" + ids);
        r.put("affected", affected);
        return Result.success(r);
    }

    @PostMapping("/batch/users")
    @PreAuthorize("@authz.has('admin.user')")
    @Operation(summary = "用户批量操作：enable/disable（自动跳过当前管理员自己）")
    public Result<Map<String, Object>> batchUsers(@RequestBody Map<String, Object> body, Authentication auth) {
        List<Long> ids = idList(body.get("ids"));
        String action = str(body.get("action"));
        if (ids.isEmpty() || action.isEmpty()) return Result.error(400, "缺少 ids 或 action");
        if (!"enable".equals(action) && !"disable".equals(action)) return Result.error(400, "不支持的操作：" + action);
        List<SysUser> targets = sysUserMapper.selectBatchIds(ids);
        List<Long> applyIds = new ArrayList<Long>();
        List<String> skipped = new ArrayList<String>();
        String meName = me(auth);
        for (SysUser u : targets) {
            if (meName != null && !meName.isEmpty() && meName.equals(u.getUsername())) { skipped.add(u.getUsername()); continue; }
            applyIds.add(u.getId());
        }
        int affected = 0;
        if (!applyIds.isEmpty()) {
            // 只更新 status：SysUser.role 有默认值 "user"，用实体 update 会把管理员角色覆盖成 user
            affected = sysUserMapper.update(null, new UpdateWrapper<SysUser>()
                    .in("id", applyIds).set("status", "enable".equals(action) ? 1 : 0));
        }
        logOp(auth, "用户", action + " " + ids.size() + " 个（成功 " + affected + (skipped.isEmpty() ? "" : "，跳过自己 " + skipped.size()) + "）：ids=" + ids);
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("affected", affected);
        r.put("skipped", skipped);
        return Result.success(r);
    }

    @PostMapping("/batch/models")
    @PreAuthorize("@authz.has('admin.model')")
    @Operation(summary = "模型批量操作：enable/disable")
    public Result<Map<String, Object>> batchModels(@RequestBody Map<String, Object> body, Authentication auth) {
        List<Long> ids = idList(body.get("ids"));
        String action = str(body.get("action"));
        if (ids.isEmpty() || action.isEmpty()) return Result.error(400, "缺少 ids 或 action");
        if (!"enable".equals(action) && !"disable".equals(action)) return Result.error(400, "不支持的操作：" + action);
        // 只更新 status：Model.category 有默认值 "general"，实体 update 会覆盖分类
        int affected = modelMapper.update(null, new UpdateWrapper<Model>()
                .in("id", ids).set("status", "enable".equals(action) ? 1 : 0));
        logOp(auth, "模型", action + " " + ids.size() + " 个（成功 " + affected + "）：ids=" + ids);
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("affected", affected);
        return Result.success(r);
    }

    @PostMapping("/batch/sensitive-words")
    @PreAuthorize("@authz.has('admin.config')")
    @Operation(summary = "敏感词批量操作：enable/disable/delete")
    public Result<Map<String, Object>> batchWords(@RequestBody Map<String, Object> body, Authentication auth) {
        List<Long> ids = idList(body.get("ids"));
        String action = str(body.get("action"));
        if (ids.isEmpty() || action.isEmpty()) return Result.error(400, "缺少 ids 或 action");
        int affected;
        if ("enable".equals(action) || "disable".equals(action)) {
            SensitiveWord patch = new SensitiveWord();
            patch.setEnabled("enable".equals(action) ? 1 : 0);
            affected = sensitiveWordMapper.update(patch, new QueryWrapper<SensitiveWord>().in("id", ids));
        } else if ("delete".equals(action)) {
            affected = sensitiveWordMapper.deleteBatchIds(ids);
        } else {
            return Result.error(400, "不支持的操作：" + action);
        }
        logOp(auth, "敏感词", action + " " + ids.size() + " 个（成功 " + affected + "）：ids=" + ids);
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("affected", affected);
        return Result.success(r);
    }

    private List<Long> idList(Object raw) {
        List<Long> ids = new ArrayList<Long>();
        if (raw instanceof Collection) {
            for (Object o : (Collection<?>) raw) {
                try { ids.add(Long.parseLong(String.valueOf(o))); } catch (NumberFormatException ignore) { }
            }
        }
        return ids;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
