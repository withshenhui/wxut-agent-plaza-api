package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import org.springframework.security.core.Authentication;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 场景分析：学生安全分析 / 学业预警分析 / 心理健康关怀。
 * 与资助分析同款分层（红黄绿灯 = 分档），只读数仓。
 * 安全：观察窗内未归寝次数 + 晚归次数（state='6' 未归；time>=22:30 晚归）。
 * 学业：最近完整学期按课程去重后的挂科门数 + 平均分（补考/重修通过不计、缓考不计；进行中学期成绩未出全不纳入）。
 * 心理：多信号组合——未归频次 + 消费骤降（近15天食堂消费 vs 前15天降幅>=60%）。
 */
@Tag(name = "AI场景分析")
@RestController
@RequestMapping("/api/v1/insight/scene")
public class SceneInsightController {

    private static final DateTimeFormatter D = DateTimeFormatter.ISO_LOCAL_DATE;

    @org.springframework.beans.factory.annotation.Autowired
    private com.wxut.agentplaza.service.PermissionService permissionService;

    @org.springframework.beans.factory.annotation.Autowired
    private com.wxut.agentplaza.config.WarehouseJdbcProvider warehouseProvider;

    @org.springframework.beans.factory.annotation.Autowired
    private com.wxut.agentplaza.service.form.FormLlmService llm;

    /** 共享只读数仓池（全后端单池） */
    private JdbcTemplate jt() {
        return warehouseProvider.get();
    }

    /** 口径阈值对象：供前端与后端规则保持单一来源，避免文案与口径逻辑漂移 */
    private static Map<String, Object> rules(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    /** 权限门（scene=safety|academic|mental） */
    private void gate(Authentication auth, String scene) {
        permissionService.assertPerm((Long) auth.getPrincipal(), "insight." + scene);
    }

    /** 范围覆写：college 范围强制本人学院 */
    private String scoped(Authentication auth, String requested) {
        return permissionService.resolveCollegeFilter((Long) auth.getPrincipal(), requested);
    }

    /** 学院分布行裁剪（college 范围只留本人学院） */
    private List<Map<String, Object>> trim(List<Map<String, Object>> rows, Authentication auth) {
        String only = scoped(auth, null);
        if (only != null) {
            final String want = only;
            rows = rows.stream().filter(r -> want.equals(r.get("n"))).collect(java.util.stream.Collectors.toList());
        }
        return rows;
    }

    /* ---------- 宿管最新日映射（姓名/学院/年级） ---------- */
    /**
     * 学生目录（姓名/学院/年级）：当日宿舍快照优先；快照里没有的学生（实习外住、走读、离校毕业班）
     * 回退 t_bzks 学籍学院代码映射——否则 KPI 计数会包含名单里看不到的学生，页面互相打架。
     */
    private static final String D_BODY =
            "SELECT xh, yxmc, njmc, xsxm FROM usr_gxai.t_zhsg_xskq WHERE date = (SELECT max(date) FROM usr_gxai.t_zhsg_xskq)" +
            " UNION ALL SELECT b.xh, CASE b.dwdm WHEN '10' THEN '机械工程学院' WHEN '20' THEN '控制工程学院'" +
            "  WHEN '30' THEN '物联网工程学院' WHEN '40' THEN '管理学院' WHEN '41' THEN '财经学院'" +
            "  WHEN '50' THEN '汽车与交通工程学院' WHEN '60' THEN '文旅学院' WHEN '70' THEN '设计艺术学院'" +
            "  WHEN 'FC0F34F07A9E468DBB409E8F74FC24A2' THEN '集成电路学院' ELSE '其他' END," +
            " b.xznj || '级', b.xm FROM usr_gxai.t_bzks b WHERE b.dke_op_type <> 'd' AND b.xh NOT IN" +
            "  (SELECT xh FROM usr_gxai.t_zhsg_xskq WHERE date = (SELECT max(date) FROM usr_gxai.t_zhsg_xskq))";
    private static final String D_MAP = "d AS MATERIALIZED (" + D_BODY + ")";
    /**
     * 名单页专用：目录以内联子查询参与 JOIN（不要 CTE 扫描）。
     * CTE 扫描代价被估为 0，11 万行目录会被规划成 Nested Loop（740×11.2 万次比较≈19s），
     * 内联派生表带真实代价后走 Hash Join（2026-12-15 实测 2.5s）。
     */
    private static final String D_INLINE = "(" + D_BODY + ") d";

    /**
     * 宿舍楼名根（→ 本楼"进"通道机名前缀），每生一行（最新宿管日快照）。
     * 「兰园B2楼」→「兰园」，与 Java dormRoot 同口径；不在最新快照的学生不参与门禁核销（走读/外住）。
     */
    private static final String DR =
            " dr AS MATERIALIZED (SELECT xh, substring(trim(jzwmc),'^[^A-Za-z0-9 ]+') AS root FROM usr_gxai.t_zhsg_xskq" +
            " WHERE date = (SELECT max(date) FROM usr_gxai.t_zhsg_xskq) AND jzwmc IS NOT NULL)";

    /** 未归夜（state='6'，剔除断供日）逐夜行：?1=起 ?2=止 */
    private static String screenCte(List<String> badDays) {
        return " screen AS MATERIALIZED (SELECT s.xh, s.date::date AS d FROM usr_gxai.t_zhsg_xskq s" +
                " WHERE s.date >= ? AND s.date < ? AND s.state = '6'" + notInDays(badDays) + ")";
    }

    /**
     * 门禁核销夜集合 (学号, 夜)：该夜 18:00–次日 06:00（北京）刷开过本楼"进"通道机。
     * 归寝判定按夜间截止时间，凌晨回楼会被记为未归——这些夜不能当失联证据。
     * 必须用 LATERAL + idx_gxai_kqmj_xgh_czrq 按(学号,时间)索引探测（24k 夜约 1s）；
     * 不要改写成 EXISTS/JOIN 形式：规划器会退化成 600 万行全表扫描（2026-12-15 实测 11s）。
     * czrq 为 UTC：18:00 / 次日 06:00（北京）= 10:00 / 22:00（UTC）。
     */
    private static final String COV =
            " cov AS MATERIALIZED (SELECT DISTINCT b.xh AS xgh, b.d FROM screen b JOIN dr ON dr.xh = b.xh" +
            " CROSS JOIN LATERAL (SELECT 1 FROM usr_gxai.t_ykt_kqmj k" +
            "  WHERE k.xgh = b.xh AND k.dke_op_type <> 'd' AND k.zdmc LIKE '%进%' AND k.zdmc LIKE dr.root || '%'" +
            "  AND k.czrq >= b.d::timestamp + interval '10 hours' AND k.czrq < b.d::timestamp + interval '22 hours'" +
            "  LIMIT 1) h)";

    /**
     * 餐厅窗口机口径（2026-12-15 与 FundingInsightController 同步扩段）：号段 1xxx–8xxx
     * （一/二/四/五/六/七/八餐厅等真实售饭终端；9xxxxx 园区/开水房终端不在段内），
     * 排除 1009 杜鹃园门禁、1010 旧淋浴机、1014/1015 会议签到机、1999 开水机；
     * 不 join 终端字典（同终端多行登记会翻倍流水）；消费时间为 UTC 须 +8 转北京。
     */
    static final String CANTEEN =
            "(c.zdbh BETWEEN 1000 AND 8999 AND c.zdbh NOT IN (1009,1010,1014,1015,1999))";
    private static final String BJ = "(c.zdsdzzsj + interval '8 hour')";
    /** 时间窗比较的 sargable 写法：+8 小时挪到常量侧（与 BJ 等价），使 idx(zdsdzzsj) 可用；参数顺序不变（start,end）。 */
    private static final String BJ_WIN = "(c.zdsdzzsj >= (?::timestamp - interval '8 hour') AND c.zdsdzzsj < (?::timestamp - interval '8 hour'))";

    /** 消费前后半月对比 CTE（?1=前半月起 ?2=前半月止 ?3=后半月起 ?4=后半月止） */
    private static final String C12 =
            " c1 AS (SELECT xgh, SUM(xfzze)/100.0 AS s1 FROM usr_gxai.t_ykt_jkb c" +
            "  WHERE " + BJ_WIN + " AND " + CANTEEN + " GROUP BY xgh)," +
            " c2 AS (SELECT xgh, SUM(xfzze)/100.0 AS s2 FROM usr_gxai.t_ykt_jkb c" +
            "  WHERE " + BJ_WIN + " AND " + CANTEEN + " GROUP BY xgh),";

    private static volatile LocalDate dormDateCache;
    private static volatile long dormDateCacheAt;

    /** 数据最新日一天才变一次：10分钟静态缓存，省每次请求的全表 max(date) */
    private LocalDate latestDormDate(JdbcTemplate jt) {
        long now = System.currentTimeMillis();
        LocalDate c = dormDateCache;
        if (c != null && now - dormDateCacheAt < 600000L) return c;
        String d = jt.queryForObject("SELECT max(date) FROM usr_gxai.t_zhsg_xskq", String.class);
        LocalDate r = d != null ? LocalDate.parse(d) : LocalDate.now().minusDays(1);
        dormDateCache = r; dormDateCacheAt = now;
        return r;
    }

    /**
     * 宿管数据异常日：当日全校 ≥80% 学生被判 state=6（归寝刷卡断供的特征，
     * 如 2026-11-19~22），这些日子会把几乎所有学生凭空算成"未归"，须剔除。
     */
    private List<String> badDormDays(JdbcTemplate jt, String s, String e) {
        return jt.queryForList(
                "SELECT date FROM usr_gxai.t_zhsg_xskq WHERE date >= ? AND date < ? GROUP BY date" +
                " HAVING COUNT(*)>=3000 AND COUNT(*) FILTER (WHERE state='6')::float / COUNT(*) >= 0.8 ORDER BY date",
                String.class, s, e);
    }

    /** 异常日剔除 SQL 片段（日期由服务端生成，字面量安全） */
    private static String notInDays(List<String> days) {
        if (days == null || days.isEmpty()) return "";
        StringBuilder b = new StringBuilder(" AND s.date NOT IN (");
        for (int i = 0; i < days.size(); i++) { if (i > 0) b.append(','); b.append('\'').append(days.get(i)).append('\''); }
        return b.append(')').toString();
    }

    /* ================= 学生安全分析 ================= */

    @GetMapping("/safety/overview")
    @Operation(summary = "安全 KPI（观察窗）")
    public Result<Map<String, Object>> safetyOverview(Authentication auth, @RequestParam(defaultValue = "30") int windowDays) {
        gate(auth, "safety");
        // 数据范围门（2026-12-15 权限审计）：聚合为全校基线，但 none/未关联学院/非学院机构不得直连拉取
        scoped(auth, null);
        JdbcTemplate jt = jt();
        LocalDate end = latestDormDate(jt);
        LocalDate start = end.minusDays(windowDays);
        String s = start.format(D), e = end.plusDays(1).format(D);
        // 归寝数据断供日（全校 80%+ 被判未归）从统计剔除，否则几乎人人被算成"未归"
        List<String> badDays = badDormDays(jt, s, e);

        String base =
                "WITH" + DR + "," + screenCte(badDays) + "," + COV + ", agg AS MATERIALIZED (" +
                " SELECT s.xh," +
                "  COUNT(*) FILTER (WHERE s.state = '6') AS raw_no_return," +
                "  COUNT(*) FILTER (WHERE s.state = '6' AND cov.xgh IS NOT NULL) AS gate_nights," +
                "  COUNT(*) FILTER (WHERE s.state = '6' AND cov.xgh IS NULL) AS no_return," +
                "  COUNT(*) FILTER (WHERE s.state <> '6' AND s.time >= '22:30') AS late," +
                "  COUNT(*) OVER () AS __active" +
                " FROM usr_gxai.t_zhsg_xskq s" +
                " LEFT JOIN cov ON cov.xgh = s.xh AND cov.d = s.date::date" +
                " WHERE s.date >= ? AND s.date < ?" + notInDays(badDays) + " GROUP BY s.xh)";
        Map<String, Object> r = new HashMap<>();
        r.put("range", start.format(D) + " ~ " + end.format(D));
        r.put("dataDate", end.format(D));
        r.put("excludedDays", badDays);
        Map<String, Object> t = jt.queryForList(base +
                " SELECT COUNT(*) FILTER (WHERE no_return >= 1) AS n_total," +
                " COUNT(*) FILTER (WHERE no_return >= 8) AS n_hi," +
                " COUNT(*) FILTER (WHERE no_return >= 3 AND no_return <= 7) AS n_mid," +
                " COUNT(*) FILTER (WHERE no_return >= 1 AND no_return <= 2) AS n_watch," +
                " COUNT(*) FILTER (WHERE raw_no_return >= 8) AS raw_hi," +
                " COUNT(*) FILTER (WHERE raw_no_return >= 3 AND raw_no_return <= 7) AS raw_mid," +
                " COUNT(*) FILTER (WHERE raw_no_return >= 1 AND raw_no_return <= 2) AS raw_watch," +
                " COALESCE(SUM(gate_nights), 0) AS gate_nights," +
                " MAX(__active) AS n_active" +
                " FROM agg WHERE raw_no_return >= 1", s, e, s, e).get(0);
        // active（窗口内在册学生数）与主聚合同源，直接取，省一次 190 万行扫描
        r.put("active", t.get("n_active"));
        r.put("hi", t.get("n_hi")); r.put("mid", t.get("n_mid")); r.put("watch", t.get("n_watch"));
        // 门禁核销（2026-12-15）：被判未归但当晚 18:00 后/次日 06:00 前刷开本楼通道机的夜，不再算未归；
        // gateNights=核销夜数，rawHi/rawMid/rawWatch=核销前档位（口径透明，前端展示前后对比）
        r.put("gateNights", t.get("gate_nights"));
        r.put("rawHi", t.get("raw_hi")); r.put("rawMid", t.get("raw_mid")); r.put("rawWatch", t.get("raw_watch"));
        // 请假表为 CDC 快照（c/u/d），须排除软删行；此前漏过滤把 1.5 万墓碑行当成"请假中"
        r.put("onLeave", jt.queryForObject(
                "SELECT COUNT(*) FROM usr_gxai.t_yzsfw_xsqjb WHERE dke_op_type <> 'd' AND kssj <= TO_CHAR(CURRENT_DATE,'YYYY-MM-DD') AND jssj >= TO_CHAR(CURRENT_DATE,'YYYY-MM-DD')", Long.class));
        r.put("rules", rules("noReturnHi", 8, "noReturnMidLo", 3, "noReturnMidHi", 7, "watchLo", 1, "watchHi", 2));
        return Result.success(r);
    }

    @GetMapping("/safety/colleges")
    @Operation(summary = "安全 学院分布")
    public Result<List<Map<String, Object>>> safetyColleges(Authentication auth, @RequestParam(defaultValue = "30") int windowDays) {
        gate(auth, "safety");
        JdbcTemplate jt = jt();
        LocalDate end = latestDormDate(jt);
        LocalDate start = end.minusDays(windowDays);
        String s = start.format(D), e = end.plusDays(1).format(D);
        List<String> badDays = badDormDays(jt, s, e);
        return Result.success(trim(jt.queryForList(
                "WITH " + D_MAP + "," + DR + "," + screenCte(badDays) + "," + COV + ", agg AS MATERIALIZED (" +
                " SELECT s.xh," +
                "  COUNT(*) FILTER (WHERE s.state = '6') AS raw_no_return," +
                "  COUNT(*) FILTER (WHERE s.state = '6' AND cov.xgh IS NULL) AS no_return," +
                "  COUNT(*) FILTER (WHERE s.state <> '6' AND s.time >= '22:30') AS late" +
                " FROM usr_gxai.t_zhsg_xskq s" +
                " LEFT JOIN cov ON cov.xgh = s.xh AND cov.d = s.date::date" +
                " WHERE s.date >= ? AND s.date < ?" + notInDays(badDays) + " GROUP BY s.xh)" +
                " SELECT d.yxmc AS n," +
                "  COUNT(*) FILTER (WHERE a.no_return >= 8) AS hi," +
                "  COUNT(*) FILTER (WHERE a.no_return >= 3 AND a.no_return <= 7) AS mid," +
                "  COUNT(*) FILTER (WHERE a.no_return >= 1 AND a.no_return <= 2) AS watch" +
                " FROM agg a JOIN d ON d.xh = a.xh WHERE a.no_return >= 1" +
                " GROUP BY d.yxmc ORDER BY d.yxmc", s, e, s, e), auth));
    }

    @GetMapping("/safety/students")
    @Operation(summary = "安全 名单")
    public Result<Map<String, Object>> safetyStudents(Authentication auth, @RequestParam(defaultValue = "30") int windowDays,
            @RequestParam(required = false) String level, @RequestParam(required = false) String college,
            @RequestParam(required = false) String q, @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        gate(auth, "safety");
        college = scoped(auth, college);
        JdbcTemplate jt = jt();
        LocalDate end = latestDormDate(jt);
        LocalDate start = end.minusDays(windowDays);
        String s = start.format(D), e = end.plusDays(1).format(D);
        return Result.success(studentsCommon(jt, "safety", s, e, level, college, q, page, size));
    }

    /* ================= 学业预警分析 ================= */

    /** 最新有效学期：近学期 isdel 为 NULL（同步未写入删除位），只排除明确删除位 '1'，否则学期会错退到 2022 */
    private String latestTerm(JdbcTemplate jt) {
        return jt.queryForObject(
                "SELECT xnxqid FROM usr_gxai.t_bzks_kscj WHERE COALESCE(isdel,'0') <> '1' GROUP BY xnxqid HAVING COUNT(*) > 1000 ORDER BY xnxqid DESC LIMIT 1", String.class);
    }

    /**
     * 学业聚合 CTE（?1=学期）：按课程去重后再算挂科门数与均分。
     * 2026-12-15 精准度核查：t_bzks_kscj 同一学期同一课程会有多行——正常考试 + 补考一/重修一，
     * 以及同步重复行。原按行数计挂科，把"补考已通过"的课程仍算挂科（30 天内 2,962 门课、
     * 2,039 名学生受影响，红灯 1,100→302）。现按 (xh, kcmc) 取最高分：补考/重修通过不计挂科；
     * 缓考（cjbsmc='缓考'，zcj 占位 0）成绩未定，不参与挂科与均分。kcdm 在本库全为空，只能用课程名。
     */
    static String academicAggCte() {
        return "k AS MATERIALIZED (SELECT xh, kcmc, MAX(zcj) AS zcj FROM usr_gxai.t_bzks_kscj" +
                " WHERE xnxqid = ? AND COALESCE(isdel,'0') <> '1' AND COALESCE(cjbsmc,'') <> '缓考'" +
                " GROUP BY xh, kcmc)," +
                " g AS MATERIALIZED (SELECT xh AS xgh, COUNT(*) FILTER (WHERE zcj < 60) AS fail_cnt," +
                " ROUND(AVG(zcj),1) AS avg_score, COUNT(*) AS courses FROM k GROUP BY xh)";
    }

    /** 单科成绩明细：同课程去重取最高分（补考通过显示 60+），缓考不列（成绩未定） */
    static String academicScoresSql() {
        return "SELECT * FROM (SELECT DISTINCT ON (kcmc) kcmc, kclbmc AS kclb, zcj AS cj, xf" +
                " FROM usr_gxai.t_bzks_kscj WHERE xh = ? AND xnxqid = ? AND COALESCE(isdel,'0') <> '1'" +
                " AND zcj IS NOT NULL AND COALESCE(cjbsmc,'') <> '缓考'" +
                " ORDER BY kcmc, zcj DESC) t ORDER BY kcmc";
    }

    /** 学期口径文案：进行中学期成绩陆续录入、未出全，自动只取最近完整学期 */
    static String academicRangeText(String term) {
        return "学期 " + term + "（最近完整学期；进行中学期成绩尚在陆续录入，未出全）";
    }

    @GetMapping("/academic/overview")
    @Operation(summary = "学业 KPI（最新有数学期）")
    public Result<Map<String, Object>> academicOverview(Authentication auth) {
        gate(auth, "academic");
        scoped(auth, null); // 数据范围门，同 safetyOverview
        JdbcTemplate jt = jt();
        String term = latestTerm(jt);
        Map<String, Object> r = new HashMap<>();
        r.put("range", academicRangeText(term));
        r.put("dataDate", term);
        Map<String, Object> t = jt.queryForList(
                "WITH " + academicAggCte() +
                " SELECT COUNT(*) AS n_total," +
                " COUNT(*) FILTER (WHERE fail_cnt >= 3) AS n_hi," +
                " COUNT(*) FILTER (WHERE fail_cnt = 2) AS n_mid," +
                " COUNT(*) FILTER (WHERE fail_cnt = 1 AND avg_score < 65) AS n_watch FROM g", term).get(0);
        r.put("hi", t.get("n_hi")); r.put("mid", t.get("n_mid")); r.put("watch", t.get("n_watch"));
        r.put("eligible", t.get("n_total"));
        r.put("active", t.get("n_total"));   // active 与 eligible 同源（该学期有成绩学生数），省一次扫描
        r.put("rules", rules("failHi", 3, "failMid", 2, "watchFail", 1, "watchAvg", 65));
        return Result.success(r);
    }

    @GetMapping("/academic/colleges")
    @Operation(summary = "学业 学院分布")
    public Result<List<Map<String, Object>>> academicColleges(Authentication auth) {
        gate(auth, "academic");
        JdbcTemplate jt = jt();
        String term = latestTerm(jt);
        return Result.success(trim(jt.queryForList(
                "WITH " + D_MAP + ", " + academicAggCte() +
                " SELECT d.yxmc AS n," +
                "  COUNT(*) FILTER (WHERE g.fail_cnt >= 3) AS hi," +
                "  COUNT(*) FILTER (WHERE g.fail_cnt = 2) AS mid," +
                "  COUNT(*) FILTER (WHERE g.fail_cnt = 1 AND g.avg_score < 65) AS watch" +
                " FROM g JOIN d ON d.xh = g.xgh GROUP BY d.yxmc ORDER BY d.yxmc", term), auth));
    }

    @GetMapping("/academic/students")
    @Operation(summary = "学业 名单")
    public Result<Map<String, Object>> academicStudents(
            Authentication auth,
            @RequestParam(required = false) String level, @RequestParam(required = false) String college,
            @RequestParam(required = false) String q, @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        gate(auth, "academic");
        college = scoped(auth, college);
        JdbcTemplate jt = jt();
        String term = latestTerm(jt);
        return Result.success(studentsCommon(jt, "academic", term, null, level, college, q, page, size));
    }

    /* ================= 心理健康关怀 ================= */

    @GetMapping("/mental/overview")
    @Operation(summary = "心理关怀 KPI（多信号组合，近30天）")
    public Result<Map<String, Object>> mentalOverview(Authentication auth) {
        gate(auth, "mental");
        scoped(auth, null); // 数据范围门，同 safetyOverview
        JdbcTemplate jt = jt();
        LocalDate cEnd = latestConsumptionDate(jt);
        String half2s = cEnd.minusDays(14).format(D), e = cEnd.plusDays(1).format(D);
        String half1s = cEnd.minusDays(29).format(D), half1e = half2s;
        LocalDate dEnd = latestDormDate(jt);
        String ds = dEnd.minusDays(29).format(D), de = dEnd.plusDays(1).format(D);
        List<String> badDays = badDormDays(jt, ds, de);

        Map<String, Object> r = new HashMap<>();
        r.put("range", half1s + " ~ " + cEnd.format(D));
        r.put("dataDate", cEnd.format(D));
        String sig =
                "WITH " + D_MAP + "," + DR + "," + screenCte(badDays) + "," + COV + "," +
                C12 +
                " nr AS MATERIALIZED (SELECT b.xh AS xgh, COUNT(*) AS raw_no_return," +
                "  COUNT(*) FILTER (WHERE cov.xgh IS NULL) AS no_return FROM screen b" +
                "  LEFT JOIN cov ON cov.xgh = b.xh AND cov.d = b.d GROUP BY b.xh)," +
                " sig AS MATERIALIZED (SELECT COALESCE(c1.xgh, c2.xgh, nr.xgh) AS xgh," +
                "  CASE WHEN c1.s1 > 0 THEN ROUND((c1.s1 - COALESCE(c2.s2,0)) / c1.s1 * 100) ELSE 0 END AS drop_pct," +
                "  COALESCE(nr.no_return, 0) AS no_return, COALESCE(nr.raw_no_return, 0) AS raw_no_return FROM (c1 FULL JOIN c2 ON c1.xgh = c2.xgh)" +
                "  FULL JOIN nr ON nr.xgh = COALESCE(c1.xgh, c2.xgh)" +
                "  WHERE c1.s1 > 0 AND COALESCE(c2.s2,0) < c1.s1 * 0.6)";
        r.put("active", jt.queryForObject("SELECT COUNT(DISTINCT c.xgh) FROM usr_gxai.t_ykt_jkb c WHERE " + BJ_WIN, Long.class, half1s, e));
        Map<String, Object> t = jt.queryForList(sig +
                " SELECT COUNT(*) AS n_total," +
                " COUNT(*) FILTER (WHERE drop_pct >= 60 AND no_return >= 3) AS n_hi," +
                " COUNT(*) FILTER (WHERE drop_pct >= 60 AND no_return < 3) AS n_mid," +
                " COUNT(*) FILTER (WHERE drop_pct >= 40 AND drop_pct < 60) AS n_watch," +
                " COALESCE(SUM(raw_no_return - no_return), 0) AS gate_nights FROM sig JOIN d ON d.xh = sig.xgh",
                ds, de, half1s, half1e, half2s, e).get(0);
        r.put("hi", t.get("n_hi")); r.put("mid", t.get("n_mid")); r.put("watch", t.get("n_watch"));
        r.put("eligible", t.get("n_total"));
        // 门禁核销：未归已扣"深夜刷开本楼通道机"的夜（口径与安全分析一致）
        r.put("gateNights", t.get("gate_nights"));
        r.put("excludedDays", badDays);
        r.put("rules", rules("dropHi", 60, "dropMidLo", 40, "noReturnHi", 3));
        return Result.success(r);
    }

    @GetMapping("/mental/colleges")
    @Operation(summary = "心理 学院分布")
    public Result<List<Map<String, Object>>> mentalColleges(Authentication auth) {
        gate(auth, "mental");
        JdbcTemplate jt = jt();
        LocalDate cEnd = latestConsumptionDate(jt);
        String half2s = cEnd.minusDays(14).format(D), e = cEnd.plusDays(1).format(D);
        String half1s = cEnd.minusDays(29).format(D), half1e = half2s;
        LocalDate dEnd = latestDormDate(jt);
        String ds = dEnd.minusDays(29).format(D), de = dEnd.plusDays(1).format(D);
        List<String> badDays = badDormDays(jt, ds, de);
        return Result.success(trim(jt.queryForList(
                "WITH " + D_MAP + "," + DR + "," + screenCte(badDays) + "," + COV + "," +
                C12 +
                " nr AS MATERIALIZED (SELECT b.xh AS xgh, COUNT(*) AS raw_no_return," +
                "  COUNT(*) FILTER (WHERE cov.xgh IS NULL) AS no_return FROM screen b" +
                "  LEFT JOIN cov ON cov.xgh = b.xh AND cov.d = b.d GROUP BY b.xh)," +
                " sig AS MATERIALIZED (SELECT COALESCE(c1.xgh, c2.xgh, nr.xgh) AS xgh," +
                "  CASE WHEN c1.s1 > 0 THEN ROUND((c1.s1 - COALESCE(c2.s2,0)) / c1.s1 * 100) ELSE 0 END AS drop_pct," +
                "  COALESCE(nr.no_return, 0) AS no_return FROM (c1 FULL JOIN c2 ON c1.xgh = c2.xgh)" +
                "  FULL JOIN nr ON nr.xgh = COALESCE(c1.xgh, c2.xgh)" +
                "  WHERE c1.s1 > 0 AND COALESCE(c2.s2,0) < c1.s1 * 0.6)" +
                " SELECT d.yxmc AS n," +
                "  COUNT(*) FILTER (WHERE sig.drop_pct >= 60 AND sig.no_return >= 3) AS hi," +
                "  COUNT(*) FILTER (WHERE sig.drop_pct >= 60 AND sig.no_return < 3) AS mid," +
                "  COUNT(*) FILTER (WHERE sig.drop_pct >= 40 AND sig.drop_pct < 60) AS watch" +
                " FROM sig JOIN d ON d.xh = sig.xgh GROUP BY d.yxmc ORDER BY d.yxmc",
                ds, de, half1s, half1e, half2s, e), auth));
    }

    @GetMapping("/mental/students")
    @Operation(summary = "心理 名单")
    public Result<Map<String, Object>> mentalStudents(
            Authentication auth,
            @RequestParam(required = false) String level, @RequestParam(required = false) String college,
            @RequestParam(required = false) String q, @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        gate(auth, "mental");
        college = scoped(auth, college);
        JdbcTemplate jt = jt();
        LocalDate cEnd = latestConsumptionDate(jt);
        String half2s = cEnd.minusDays(14).format(D), e = cEnd.plusDays(1).format(D);
        String half1s = cEnd.minusDays(29).format(D), half1e = half2s;
        LocalDate dEnd = latestDormDate(jt);
        String ds = dEnd.minusDays(29).format(D), de = dEnd.plusDays(1).format(D);
        return Result.success(mentalStudentsImpl(jt, half1s, half1e, half2s, e, ds, de, level, college, q, page, size));
    }

    /* ---------- 详情：学生档案 + 分维度核验数据包 ---------- */

    /** 政治面貌代码 → 中文（GB/T 4762；未知代码不渲染原始数字） */
    static String zzmmOf(String dm) {
        if (dm == null) return null;
        switch (dm.trim()) {
            case "01": return "中共党员"; case "02": return "中共预备党员"; case "03": return "共青团员";
            case "04": return "民革会员"; case "05": return "民盟盟员"; case "06": return "民建会员";
            case "07": return "民进会员"; case "08": return "农工党党员"; case "09": return "致公党党员";
            case "10": return "九三学社社员"; case "11": return "台盟盟员"; case "12": return "无党派人士";
            case "13": return "群众"; default: return null;
        }
    }

    /** 民族代码 → 中文（GB/T 3304-1991；00=未采集，未知代码返回 null，绝不渲染代码数字） */
    static String mzOf(String dm) {
        if (dm == null) return null;
        String[] names = { "", "汉族", "蒙古族", "回族", "藏族", "维吾尔族", "苗族", "彝族", "壮族", "布依族",
                "朝鲜族", "满族", "侗族", "瑶族", "白族", "土家族", "哈尼族", "哈萨克族", "傣族", "黎族",
                "傈僳族", "佤族", "畲族", "高山族", "拉祜族", "水族", "东乡族", "纳西族", "景颇族", "柯尔克孜族",
                "土族", "达斡尔族", "仫佬族", "羌族", "布朗族", "撒拉族", "毛南族", "仡佬族", "锡伯族", "阿昌族",
                "普米族", "塔吉克族", "怒族", "乌孜别克族", "俄罗斯族", "鄂温克族", "德昂族", "保安族", "裕固族",
                "京族", "塔塔尔族", "独龙族", "鄂伦春族", "赫哲族", "门巴族", "珞巴族", "基诺族" };
        String t = dm.trim();
        if (t.length() != 2 || !Character.isDigit(t.charAt(0)) || !Character.isDigit(t.charAt(1))) return null;
        int i = Integer.parseInt(t);
        return (i >= 1 && i <= 56) ? names[i] : null;
    }

    /**
     * 宿管异常日说明（AI 上下文 / 页面注记）：某日全校 80% 以上学生被判未归，
     * 是归寝刷卡断供的典型特征，须从统计中剔除，避免把数据事故算成学生行为。
     */
    static String dormAnomalyNote(java.util.List<String> days) {
        if (days == null || days.isEmpty()) return "";
        return "宿管数据异常日 " + String.join("、", days)
                + "（当日全校 80% 以上学生无归寝刷卡记录，疑归寝数据断供），未计入上述未归统计。\n";
    }

    private static String nz(Object v) { return v == null ? "" : String.valueOf(v).trim(); }

    /**
     * 消费概况文本（AI 上下文）：coverDays 为 null（视图未统计）渲染"未统计"，绝不输出 null；
     * 消费表最新日早于宿舍观察窗末日时注明数据截至日——断供期的"0 顿"不能当行为事实。
     */
    static String consumptionLineText(int meals, double spend, Integer coverDays, int win, String consEnd, String dormEnd) {
        StringBuilder t = new StringBuilder();
        t.append("食堂就餐 ").append(meals).append(" 顿，覆盖 ")
         .append(coverDays == null ? "未统计" : coverDays + "/" + win)
         .append(" 天，总支出 ").append(String.format("%.0f", spend)).append(" 元，单顿均价 ")
         .append(meals > 0 ? String.format("%.2f", spend / meals) : "—").append(" 元");
        if (consEnd != null && dormEnd != null && consEnd.compareTo(dormEnd) < 0) {
            t.append("（食堂消费数据截至 ").append(consEnd).append("，此后流水尚未入库，0 顿不代表未就餐）");
        }
        return t.toString();
    }

    /** 窗口前最近一次已结束请假的背景说明；无记录返回空串。 */
    static String leaveBackdropText(Map<String, Object> recentLeave) {
        if (recentLeave == null) return "";
        Object st = recentLeave.get("start_date"), en = recentLeave.get("end_date");
        if (st == null || en == null) return "";
        String qj = nz(recentLeave.get("qjlx"));
        String rs = nz(recentLeave.get("reason"));
        StringBuilder b = new StringBuilder("补充背景：该生在观察窗开始前最近一次请假为 " + st + " ~ " + en)
                .append(qj.isEmpty() ? "" : "（" + qj + (rs.isEmpty() ? "" : "：" + rs) + "）")
                .append("；观察窗内没有覆盖未归日期的请假记录，请核实是否续假、已返校或外出实习。");
        if (isMilitaryLeave(rs)) {
            b.append("注意：请假原因涉及役前训练/应征入伍等兵役事项，长期未归可能属兵役期间正常离校，")
             .append("应先核对学籍状态（参军保留学籍/休学）与返校安排，不宜按失联或违纪处理。");
        }
        return b.toString();
    }

    /**
     * 请假原因中的兵役信号（2026-12-15 黄宇昂核实）：役前训练/新兵连/入伍报到等，
     * 长期未归属正常离校。"部队"单字不匹配——「去部队医院看病」「在部队时半月板伤」都会误命中。
     */
    static boolean isMilitaryLeave(String reason) {
        if (reason == null) return false;
        String s = reason.trim();
        if (s.isEmpty()) return false;
        return s.contains("役前") || s.contains("新兵") || s.contains("入伍") || s.contains("参军")
                || s.contains("服役") || s.contains("当兵");
    }

    /** AI 上下文中的单条请假文本：「起(类型：原因)」——原因不能丢，它常决定离校性质。 */
    static String leaveLineText(Map<String, Object> l) {
        String qj = nz(l.get("qjlx"));
        String rs = nz(l.get("reason"));
        return nz(l.get("start_date")) + "(" + qj + (rs.isEmpty() ? "" : "：" + rs) + ")";
    }

    /** 未归寝口径提示：避免把"无归寝刷卡"直接当成失联/违纪。 */
    static String dormCaveatText() {
        return "口径提示：未归寝仅表示当日无归寝刷卡记录——请假离校、走宿/外住、实习在外者同样没有刷卡；"
                + "若同期食堂消费显示白天仍在校，应优先核实是否走宿、外住或实习，而非直接判定失联或违纪。\n";
    }

    /** 楼名取中文前缀（如「兰园B2楼」→「兰园」），用于匹配通道机名称。 */
    static String dormRoot(String dormLabel) {
        if (dormLabel == null) return null;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < dormLabel.length(); i++) {
            char ch = dormLabel.charAt(i);
            if (Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN) b.append(ch); else break;
        }
        return b.length() >= 2 ? b.toString() : null;
    }

    /** 单夜是否有"深夜回楼"门禁证据：当晚 ≥18:00 或次日 <06:00 刷开本楼"进"通道机。 */
    static boolean gateHit(String d, Map<String, java.util.List<String>> entries) {
        String day = d.length() > 10 ? d.substring(0, 10) : d;
        LocalDate date;
        try { date = LocalDate.parse(day); } catch (Exception e) { return false; }
        for (String t : entries.getOrDefault(day, java.util.Collections.<String>emptyList())) {
            if (t.compareTo("18:00") >= 0) return true;
        }
        for (String t : entries.getOrDefault(date.plusDays(1).toString(), java.util.Collections.<String>emptyList())) {
            if (t.compareTo("06:00") < 0) return true;
        }
        return false;
    }

    /**
     * 门禁核验：未归夜里，有多少夜实际在当晚 18:00 后或次日 06:00 前刷开过宿舍楼通道机。
     * 归寝判定按夜间截止时间，凌晨回楼会被记成"未归"，这部分不能当失联证据。
     */
    static int countLateReturnNights(java.util.List<Map<String, Object>> nights, Map<String, java.util.List<String>> entries) {
        int n = 0;
        for (Map<String, Object> nt : nights) {
            if (Boolean.TRUE.equals(nt.get("onLeave"))) continue;
            Object st = nt.get("state");
            if (st != null && !"6".equals(String.valueOf(st))) continue; // 只核验"未归"夜
            if (gateHit(nz(nt.get("date")), entries)) n++;
        }
        return n;
    }

    /** 给每个夜打 gateCovered 标记（请假夜不参与），返回核销夜数；详情页逐夜展示与净未归口径共用。 */
    static int markGateCovered(java.util.List<Map<String, Object>> nights, Map<String, java.util.List<String>> entries) {
        int n = 0;
        for (Map<String, Object> nt : nights) {
            boolean covered = false;
            if (!Boolean.TRUE.equals(nt.get("onLeave"))) {
                Object st = nt.get("state");
                if (st == null || "6".equals(String.valueOf(st))) covered = gateHit(nz(nt.get("date")), entries);
            }
            nt.put("gateCovered", covered);
            if (covered) n++;
        }
        return n;
    }

    /** 净未归：state='6' 且既未请假、也未被门禁核销的夜数（stats 与 AI 上下文共用）。 */
    static int netUnreturned(java.util.List<Map<String, Object>> nights) {
        int n = 0;
        for (Map<String, Object> nt : nights) {
            Object st = nt.get("state");
            if (st != null && !"6".equals(String.valueOf(st))) continue;
            if (Boolean.TRUE.equals(nt.get("onLeave"))) continue;
            if (Boolean.TRUE.equals(nt.get("gateCovered"))) continue;
            n++;
        }
        return n;
    }

    /**
     * 学生详情（四工作台共用）。
     * profile：学籍档案（籍贯/生源/通讯地址/民族/政治面貌/出生，t_bzks 覆盖约 43%，缺省不返回）。
     * 按维度返回差异化核验数据：safety/mental=未归明细+请假交叉；academic=单科成绩明细；
     * funding/mental=食堂消费趋势（判断消费变化是行为骤变还是长期习惯）。
     */
    @GetMapping("/detail")
    @Operation(summary = "学生详情：档案 + 维度核验数据")
    public Result<Map<String, Object>> detail(Authentication auth, @RequestParam String studentId,
            @RequestParam(defaultValue = "30") int windowDays,
            @RequestParam(required = false, defaultValue = "scene") String view) {
        Long uid = (Long) auth.getPrincipal();
        if (!permissionService.has(uid, "insight.safety") && !permissionService.has(uid, "insight.mental")
                && !permissionService.has(uid, "insight.academic") && !permissionService.has(uid, "insight.funding")) {
            throw new com.wxut.agentplaza.exception.BusinessException(403, "无权使用该功能，如需开通请联系管理员");
        }
        JdbcTemplate jt = jt();
        String only = scoped(auth, null);
        if (only != null) {
            List<String> belongs = jt.queryForList(
                    "SELECT DISTINCT yxmc FROM usr_gxai.t_zhsg_xskq WHERE xh = ? LIMIT 1", String.class, studentId);
            String studentCollege = belongs.isEmpty() ? null : belongs.get(0);
            String mapped = studentCollege == null ? null : (com.wxut.agentplaza.service.impl.CollegeSyncServiceImpl.collegeNameOf(studentCollege));
            if (mapped == null || !mapped.equals(only)) {
                throw new com.wxut.agentplaza.exception.BusinessException(403, "该学生不在您所在学院的数据范围内");
            }
        }
        return Result.success(buildDetail(studentId, windowDays, view));
    }
    /** 详情数据组装（detail 与 detail/ai 共用） */
    private Map<String, Object> buildDetail(String studentId, int windowDays, String view) {
        JdbcTemplate jt = jt();
        Map<String, Object> r = new HashMap<>();

        /* 学籍档案（t_bzks，字段可空率高，有值才返回） */
        List<Map<String, Object>> prof = jt.queryForList(
                "SELECT jgdm, syszd, txdz, mzdm, zzmmdm, csrq::text, xbdm FROM usr_gxai.t_bzks" +
                " WHERE xh = ? AND dke_op_type <> 'd' AND (jgdm IS NOT NULL OR syszd IS NOT NULL OR txdz IS NOT NULL) LIMIT 1", studentId);
        if (!prof.isEmpty()) {
            Map<String, Object> p = new HashMap<>();
            Map<String, Object> row = prof.get(0);
            String jg = nz(row.get("jgdm")); if (!jg.isEmpty()) p.put("jg", jg);
            String sy = nz(row.get("syszd")); if (!sy.isEmpty()) p.put("sy", sy);
            String tx = nz(row.get("txdz")); if (!tx.isEmpty()) p.put("tx", tx);
            String mz = mzOf(nz(row.get("mzdm"))); if (mz != null) p.put("mz", mz);
            String xb = nz(row.get("xbdm")); if ("1".equals(xb)) p.put("xb", "男"); else if ("2".equals(xb)) p.put("xb", "女");
            String zz = zzmmOf(nz(row.get("zzmmdm"))); if (zz != null) p.put("zz", zz);
            String cs = nz(row.get("csrq")); if (!cs.isEmpty() && !"1900-01-01".equals(cs)) p.put("cs", cs);
            if (!p.isEmpty()) r.put("profile", p);
        }
        /* 宿舍信息（宿管最新日） */
        LocalDate dMax = latestDormDate(jt);
        List<Map<String, Object>> dorm = jt.queryForList(
                "SELECT jzwmc, lcmc, fjmc FROM usr_gxai.t_zhsg_xskq WHERE xh = ? AND date = ? LIMIT 1", studentId, dMax.format(D));
        if (!dorm.isEmpty() && dorm.get(0).get("fjmc") != null) {
            Map<String, Object> d = dorm.get(0);
            r.put("dorm", nz(d.get("jzwmc")) + " " + nz(d.get("lcmc")) + " " + nz(d.get("fjmc")));
        }

        LocalDate dEnd = latestDormDate(jt);
        LocalDate dStart = dEnd.minusDays(windowDays);
        String ds = dStart.format(D), de = dEnd.plusDays(1).format(D);
        r.put("dormEnd", dEnd.format(D));

        /* safety/mental：未归明细 + 请假交叉（原有逻辑） */
        boolean wantNights = "safety".equals(view) || "mental".equals(view) || "scene".equals(view);
        if (wantNights) {
            List<String> badDays = badDormDays(jt, ds, de);
            r.put("excludedDays", badDays);
            List<Map<String, Object>> nights = jt.queryForList(
                    "SELECT date, time, state FROM usr_gxai.t_zhsg_xskq s" +
                    " WHERE s.xh = ? AND s.date >= ? AND s.date < ?" + notInDays(badDays) +
                    " AND (s.state = '6' OR (s.state <> '6' AND s.time >= '22:30'))" +
                    " ORDER BY s.date DESC", studentId, ds, de);
            List<Map<String, Object>> leaves = jt.queryForList(
                    "SELECT kssj::date AS start_date, jssj::date AS end_date, qjlx, left(wcsy, 30) AS reason" +
                    " FROM usr_gxai.t_yzsfw_xsqjb WHERE xh = ? AND dke_op_type <> 'd'" +
                    " AND jssj >= ? AND kssj <= ?" +
                    " ORDER BY kssj DESC LIMIT 20", studentId, ds + " 00:00", de + " 23:59");
            java.util.Set<String> leaveDays = new java.util.HashSet<>();
            for (Map<String, Object> lv : leaves) {
                LocalDate st = LocalDate.parse(String.valueOf(lv.get("start_date")).substring(0, 10));
                LocalDate en = LocalDate.parse(String.valueOf(lv.get("end_date")).substring(0, 10));
                for (LocalDate d = st; !d.isAfter(en); d = d.plusDays(1)) leaveDays.add(d.toString());
            }
            int matched = 0, unmatched = 0;
            List<Map<String, Object>> rowsOut = new java.util.ArrayList<>();
            for (Map<String, Object> n : nights) {
                String d = String.valueOf(n.get("date"));
                boolean onLeave = leaveDays.contains(d.length() > 10 ? d.substring(0, 10) : d);
                if (onLeave) matched++; else unmatched++;
                Map<String, Object> row = new HashMap<>(n);
                row.put("onLeave", onLeave);
                rowsOut.add(row);
            }
            r.put("nights", rowsOut);
            r.put("leaves", leaves);
            r.put("matched", matched);
            r.put("unmatched", unmatched);
            /* 门禁核验：未归夜里是否其实有本楼通道机进楼（归寝判定按夜间截止时间，凌晨回楼会被记未归） */
            try {
                String dormLabel = (String) r.get("dorm");
                String root = dormRoot(dormLabel);
                String gateSql = "SELECT to_char(czrq + interval '8 hour', 'YYYY-MM-DD') AS d," +
                        " to_char(czrq + interval '8 hour', 'HH24:MI:SS') AS t, zdmc" +
                        " FROM usr_gxai.t_ykt_kqmj WHERE xgh = ? AND dke_op_type <> 'd'" +
                        " AND (czrq + interval '8 hour') >= ?::timestamp AND (czrq + interval '8 hour') < ?::timestamp";
                List<Map<String, Object>> gates = jt.queryForList(gateSql, studentId, ds + " 00:00", dEnd.plusDays(2).format(D) + " 00:00");
                Map<String, java.util.List<String>> entries = new HashMap<>();
                int gateCount = 0;
                for (Map<String, Object> g : gates) {
                    String zd = nz(g.get("zdmc"));
                    if (zd.isEmpty() || !zd.contains("进")) continue;
                    if (root != null && !zd.startsWith(root)) continue;
                    String d = String.valueOf(g.get("d"));
                    entries.computeIfAbsent(d, k -> new java.util.ArrayList<>()).add(String.valueOf(g.get("t")));
                    gateCount++;
                }
                r.put("gateEntries", gateCount);
                // 逐夜打"门禁核销"标记（核销夜数 = 未归夜中当晚18:00后/次日06:00前进本楼的夜）
                r.put("lateReturnNights", markGateCovered(rowsOut, entries));
            } catch (Exception ignore) {
                // 门禁核验失败不影响详情主链路
            }
            // 原始未归（未扣请假/门禁）与净未归（扣请假+门禁），列表/详情/AI 口径透明
            int rawNoReturn = 0;
            for (Map<String, Object> nt : rowsOut) {
                if ("6".equals(String.valueOf(nt.get("state")))) rawNoReturn++;
            }
            r.put("noReturnRaw", rawNoReturn);
            r.put("noReturnNet", netUnreturned(rowsOut));
            /* 窗口开始前最近一次已结束的请假：长假背景，避免 AI 把"窗口内无请假"说成"从未请假" */
            List<Map<String, Object>> prevLeaves = jt.queryForList(
                    "SELECT kssj::date AS start_date, jssj::date AS end_date, qjlx, left(wcsy, 30) AS reason" +
                    " FROM usr_gxai.t_yzsfw_xsqjb WHERE xh = ? AND dke_op_type <> 'd' AND jssj < ?" +
                    " ORDER BY jssj DESC LIMIT 1", studentId, ds + " 00:00");
            r.put("recentLeave", prevLeaves.isEmpty() ? null : prevLeaves.get(0));
            /* 兵役信号（窗口内请假或窗口前最近请假的原因命中役前/新兵/入伍等）：前端提示"长期离校可能属兵役期"，避免被当失联 */
            boolean militaryLeave = false;
            for (Map<String, Object> lv : leaves) militaryLeave = militaryLeave || isMilitaryLeave(nz(lv.get("reason")));
            if (!prevLeaves.isEmpty()) militaryLeave = militaryLeave || isMilitaryLeave(nz(prevLeaves.get(0).get("reason")));
            r.put("militaryLeave", militaryLeave);
        }

        /* academic：单科成绩明细（与 KPI 同源 t_bzks_kscj：zcj 为数值分，等级制课程已折算；
           原用 t_jw_xscjjd 的 cj 文本（优/良/及格）会被当成 0 分，虚增"不及格"） */
        if ("academic".equals(view) || "scene".equals(view)) {
            List<String> terms = jt.queryForList(
                    "SELECT k.xnxqid FROM usr_gxai.t_bzks_kscj k WHERE k.xh = ? AND COALESCE(k.isdel,'0') <> '1'" +
                    " AND k.xnxqid IN (SELECT xnxqid FROM usr_gxai.t_bzks_kscj WHERE COALESCE(isdel,'0') <> '1' GROUP BY xnxqid HAVING COUNT(*) > 1000)" +
                    " ORDER BY k.xnxqid DESC LIMIT 1", String.class, studentId);
            if (!terms.isEmpty()) {
                String term = terms.get(0);
                List<Map<String, Object>> scores = jt.queryForList(academicScoresSql(), studentId, term);
                r.put("term", term);
                r.put("scores", scores);
            }
        }

        /* 安全/心理/资助：食堂消费趋势（按周聚合，观察窗内）——安全视角用于佐证"是否在校"，academic 不查 */
        if (!"academic".equals(view)) {
            LocalDate cEnd = latestConsumptionDate(jt);
            String cs2 = cEnd.minusDays(windowDays).format(D), ce2 = cEnd.plusDays(1).format(D);
            List<Map<String, Object>> trend = jt.queryForList(
                    "SELECT to_char(" + BJ + " - interval '3 day', 'IW') AS wk," +
                    " COUNT(*) AS meals, ROUND(SUM(xfzze)/100.0) AS amt" +
                    " FROM usr_gxai.t_ykt_jkb c WHERE " + BJ_WIN + " AND " + CANTEEN +
                    " AND c.xgh = ? GROUP BY 1 ORDER BY 1", cs2, ce2, studentId);
            r.put("consumption", trend);
            r.put("consEnd", cEnd.format(D));
        }

        /* mental：共餐伙伴双口径（严格=同窗口机±60秒≥3天=稳定饭友[可展示]；宽=同餐厅±2分钟=陪伴判定→独餐率[线索]） */
        if ("mental".equals(view) || "scene".equals(view)) {
            try {
                List<Map<String, Object>> comps = jt.queryForList(
                        "SELECT b.xgh, COUNT(DISTINCT (" + "(b.zdsdzzsj + interval '8 hour'))::date) AS days, COUNT(*) AS times" +
                        " FROM usr_gxai.t_ykt_jkb a JOIN usr_gxai.t_ykt_jkb b" +
                        " ON b.xgh <> a.xgh AND b.zdbh = a.zdbh" +
                        " AND b.zdsdzzsj BETWEEN a.zdsdzzsj - interval '60 second' AND a.zdsdzzsj + interval '60 second'" +
                        " WHERE a.xgh = ? AND " + "(a.zdsdzzsj + interval '8 hour') >= ?::timestamp AND (a.zdsdzzsj + interval '8 hour') < ?::timestamp" +
                        " AND (a.zdbh BETWEEN 1000 AND 8999 AND a.zdbh NOT IN (1009,1010,1014,1015,1999))" +
                        " GROUP BY b.xgh HAVING COUNT(DISTINCT (" + "(b.zdsdzzsj + interval '8 hour'))::date) >= 3" +
                        " ORDER BY days DESC, times DESC LIMIT 8", studentId, ds + " 00:00", de + " 23:59");
                List<String> compXghs = new java.util.ArrayList<>();
                for (Map<String, Object> c : comps) compXghs.add(String.valueOf(c.get("xgh")));
                java.util.Map<String, String> compNames = new java.util.HashMap<>();
                if (!compXghs.isEmpty()) {
                    String in = String.join(",", java.util.Collections.nCopies(compXghs.size(), "?"));
                    Object[] args = new Object[compXghs.size() + 1];
                    args[0] = latestDormDate(jt).format(D);
                    for (int i = 0; i < compXghs.size(); i++) args[i + 1] = compXghs.get(i);
                    List<Map<String, Object>> named = jt.queryForList(
                            "SELECT DISTINCT xh, xsxm FROM usr_gxai.t_zhsg_xskq WHERE date = ? AND xh IN (" + in + ")", args);
                    for (Map<String, Object> n : named) compNames.put(String.valueOf(n.get("xh")), nz(n.get("xsxm")));
                }
                List<Map<String, Object>> top = new java.util.ArrayList<>();
                for (Map<String, Object> c : comps) {
                    Map<String, Object> m = new HashMap<>();
                    m.put("name", compNames.getOrDefault(String.valueOf(c.get("xgh")), "同学" + c.get("xgh")));
                    m.put("days", ((Number) c.get("days")).intValue());
                    m.put("times", ((Number) c.get("times")).intValue());
                    top.add(m);
                }
                // 宽口径陪伴判定（同餐厅=终端号段同食堂 ±2分钟，只算天数不产名单）
                int companyDays = jt.queryForObject(
                        "SELECT COUNT(DISTINCT d) FROM (" +
                        " SELECT (b.zdsdzzsj + interval '8 hour')::date AS d FROM usr_gxai.t_ykt_jkb a JOIN usr_gxai.t_ykt_jkb b" +
                        " ON b.xgh <> a.xgh" +
                        " AND (b.zdbh / 100) = (a.zdbh / 100)" +
                        " AND b.zdsdzzsj BETWEEN a.zdsdzzsj - interval '2 minute' AND a.zdsdzzsj + interval '2 minute'" +
                        " WHERE a.xgh = ? AND " + "(a.zdsdzzsj + interval '8 hour') >= ?::timestamp AND (a.zdsdzzsj + interval '8 hour') < ?::timestamp" +
                        " AND (a.zdbh BETWEEN 1000 AND 8999 AND a.zdbh NOT IN (1009,1010,1014,1015,1999))" +
                        " GROUP BY (" + "(b.zdsdzzsj + interval '8 hour'))::date) t", Integer.class, studentId, ds + " 00:00", de + " 23:59");
                // 独餐率 = 1 - 有陪伴天数/就餐覆盖天数（本块先于排除项核验跑，coverDays需自查）
                int coverDaysC = 0;
                try {
                    Number covN = (Number) jt.queryForObject(
                            "SELECT COUNT(DISTINCT (" + BJ + ")::date) FROM usr_gxai.t_ykt_jkb c WHERE " + BJ_WIN + " AND " + CANTEEN +
                            " AND c.xgh = ?", Integer.class, ds + " 00:00", de + " 23:59", studentId);
                    if (covN != null) coverDaysC = covN.intValue();
                } catch (Exception ignore) {}
                Map<String, Object> comp = new HashMap<>();
                comp.put("stable", comps.size());
                comp.put("top", top);
                comp.put("companyDays", companyDays);
                comp.put("soloRate", coverDaysC > 0 ? Math.round((1.0 - (double) companyDays / coverDaysC) * 100) : null);
                r.put("companions", comp);
            } catch (Exception e) {
                // 共餐计算失败不影响详情主链路
            }
        }

        /* 排除项核验真实数据（请假天数 + 消费覆盖天数 + 单笔最大）——safety/mental/funding/scene 都需要 */
        if (!"academic".equals(view)) {
            List<Map<String, Object>> leaves = jt.queryForList(
                    "SELECT kssj::date AS start_date, jssj::date AS end_date, qjlx, left(wcsy, 30) AS reason" +
                    " FROM usr_gxai.t_yzsfw_xsqjb WHERE xh = ? AND dke_op_type <> 'd'" +
                    " AND jssj >= ? AND kssj <= ?" +
                    " ORDER BY kssj DESC LIMIT 20", studentId, ds + " 00:00", de + " 23:59");
            java.util.Set<String> leaveDays = new java.util.HashSet<>();
            for (Map<String, Object> lv : leaves) {
                LocalDate st = LocalDate.parse(String.valueOf(lv.get("start_date")).substring(0, 10));
                LocalDate en = LocalDate.parse(String.valueOf(lv.get("end_date")).substring(0, 10));
                for (LocalDate d = st; !d.isAfter(en); d = d.plusDays(1)) leaveDays.add(d.toString());
            }
            r.put("leaves", leaves);
            r.put("leaveDays", leaveDays.size());
            Map<String, Object> cov = jt.queryForMap(
                    "SELECT COUNT(DISTINCT (" + BJ + ")::date) AS cover, COALESCE(MAX(xfzze), 0) AS max_amt" +
                    " FROM usr_gxai.t_ykt_jkb c WHERE " + BJ_WIN + " AND " + CANTEEN +
                    " AND c.xgh = ?", ds, de, studentId);
            r.put("coverDays", ((Number) cov.get("cover")).intValue());
            r.put("maxAmt", ((Number) cov.get("max_amt")).doubleValue() / 100.0);
        }
        return r;
    }

    private static final String AI_SYS =
            "你是高校学生资助工作的数据分析助手。基于给定的学生数据写一段深度分析，供辅导员人工核实时参考。"
            + "要求：1) 交叉综合所有维度（消费结构与同群分位对比、周消费趋势形态、请假与消费变化的关系、档案背景）；"
            + "2) 明确指出2-3条最值得辅导员关注的证据；3) 给出谨慎的判断方向与下一步具体建议（如谈心谈话、家庭情况核实、按资助流程处理）；"
            + "4) 220字以内；5) 只使用给定数据，不得编造或外推未提供的数据；6) 措辞温和克制，不给学生贴标签，结尾提醒结果仅供人工核实参考、勿向学生提及被系统识别。";

    /** AI深度分析：SSE流式——服务端组装完整上下文 → 当前生效大模型边生成边推 */
    @GetMapping(value = "/detail/ai", produces = org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "学生详情AI深度分析（LLM，SSE流式）")
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter detailAi(Authentication auth, @RequestParam String studentId,
            @RequestParam(defaultValue = "30") int windowDays,
            @RequestParam(required = false, defaultValue = "funding") String view,
            @RequestParam(required = false) Integer pct,
            @RequestParam(required = false) String level,
            javax.servlet.http.HttpServletResponse response) {
        // 关闭nginx对该响应的缓冲，保证SSE增量不被攒到结束一次性下发
        response.setHeader("X-Accel-Buffering", "no");
        Long uid = (Long) auth.getPrincipal();
        if (!permissionService.has(uid, "insight.safety") && !permissionService.has(uid, "insight.mental")
                && !permissionService.has(uid, "insight.academic") && !permissionService.has(uid, "insight.funding")) {
            throw new com.wxut.agentplaza.exception.BusinessException(403, "无权使用该功能，如需开通请联系管理员");
        }
        JdbcTemplate jt = jt();
        String only = scoped(auth, null);
        if (only != null) {
            List<String> belongs = jt.queryForList(
                    "SELECT DISTINCT yxmc FROM usr_gxai.t_zhsg_xskq WHERE xh = ? LIMIT 1", String.class, studentId);
            String studentCollege = belongs.isEmpty() ? null : belongs.get(0);
            String mapped = studentCollege == null ? null : (com.wxut.agentplaza.service.impl.CollegeSyncServiceImpl.collegeNameOf(studentCollege));
            if (mapped == null || !mapped.equals(only)) {
                throw new com.wxut.agentplaza.exception.BusinessException(403, "该学生不在您所在学院的数据范围内");
            }
        }
        String safeLevel = ("hi".equals(level) || "mid".equals(level) || "watch".equals(level)) ? level : null;
        int safePct = (pct != null && pct >= 0 && pct <= 100) ? pct : -1;
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter =
                new org.springframework.web.servlet.mvc.method.annotation.SseEmitter(120000L);
        new Thread(new Runnable() {
            public void run() {
                try {
                    // 首事件立即冲刷响应链路（防代理攒流）
                    emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().comment("ready"));
                    Map<String, Object> d = buildDetail(studentId, windowDays, view);
                    String ctx = aiContext(d, windowDays, safePct, safeLevel, view);
                    final org.springframework.web.servlet.mvc.method.annotation.SseEmitter em = emitter;
                    // 推理模型：思考增量发 think 事件（前端灰字显示），正文增量发默认 data 事件
                    llm.chatStream(AI_SYS, ctx,
                        new java.util.function.Consumer<String>() {
                            public void accept(String think) {
                                try { em.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().name("think").data(think)); }
                                catch (Exception ignore) {}
                            }
                        },
                        new java.util.function.Consumer<String>() {
                            public void accept(String delta) {
                                try { em.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().data(delta)); }
                                catch (Exception ignore) {}
                            }
                        }, uid); // spec §5.3：异步线程 SecurityContext 为空，用请求线程取好的 uid 显式记账
                    emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().name("done").data("[DONE]"));
                    emitter.complete();
                } catch (Exception e) {
                    try {
                        if (e instanceof com.wxut.agentplaza.exception.ContextExceededException) {
                            // 上下文超长：发结构化 error 事件（code=context_exceeded），不透传上游原始报错
                            emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().name("error")
                                    .data(com.wxut.agentplaza.exception.ContextExceededException.sseData()));
                        } else {
                            emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().name("error")
                                    .data("ai_unavailable"));
                        }
                        emitter.complete();
                    } catch (Exception ignore) {}
                }
            }
        }, "insight-detail-ai").start();
        return emitter;
    }

    private String aiContext(Map<String, Object> d, int win, int safePct, String safeLevel, String view) {
        StringBuilder sb = new StringBuilder();
        if (!"funding".equals(view)) {
            // 安全/学业/心理视图：夜归/成绩/共餐等视图化上下文
            List<Map<String, Object>> nights = (List<Map<String, Object>>) d.get("nights");
            if (nights != null && !nights.isEmpty()) {
                sb.append("观察窗内晚归/未归 ").append(nights.size()).append(" 次，其中已请假对应 ")
                  .append(d.get("matched")).append(" 次、未请假 ").append(d.get("unmatched")).append(" 次，明细（最多8条）：");
                for (int i = 0; i < Math.min(nights.size(), 8); i++) {
                    Map<String, Object> n = nights.get(i);
                    sb.append(String.valueOf(n.get("date"))).append(Boolean.TRUE.equals(n.get("onLeave")) ? "(已请假)" : "(未请假)").append("；");
                }
                sb.append("\n");
                String backdrop = leaveBackdropText((Map<String, Object>) d.get("recentLeave"));
                if (!backdrop.isEmpty()) sb.append(backdrop).append("\n");
                sb.append(dormCaveatText());
                java.util.List<String> badDays = (java.util.List<String>) d.get("excludedDays");
                sb.append(dormAnomalyNote(badDays));
                Object lrn = d.get("lateReturnNights");
                if (lrn instanceof Number && ((Number) lrn).intValue() > 0) {
                    Object net = d.get("noReturnNet");
                    sb.append("门禁核验：上述未归夜中有 ").append(((Number) lrn).intValue())
                      .append(" 夜在当晚 18:00 后或次日 06:00 前有本楼通道机进楼记录（归寝判定按夜间截止时间，凌晨回楼会被记为未归），已核销；")
                      .append("该生净未归 ").append(net == null ? "?" : net).append(" 夜（已扣请假对应 ")
                      .append(d.get("matched")).append(" 夜与门禁核销夜），应先核实深夜去向与在寝情况。\n");
                }
            }
            List<Map<String, Object>> scores = (List<Map<String, Object>>) d.get("scores");
            if (scores != null && !scores.isEmpty()) {
                int fail = 0; double sum = 0;
                for (Map<String, Object> s : scores) {
                    double cj = 0;
                    try { cj = Double.parseDouble(nz(s.get("cj"))); } catch (Exception ignore) {}
                    sum += cj; if (cj < 60) fail++;
                }
                sb.append(d.get("term")).append("学期成绩：").append(scores.size()).append("门，均分")
                  .append(String.format("%.1f", sum / scores.size())).append("，不及格").append(fail).append("门，明细（最多8门）：");
                for (int i = 0; i < Math.min(scores.size(), 8); i++) {
                    Map<String, Object> s = scores.get(i);
                    sb.append(nz(s.get("kcmc"))).append("=").append(nz(s.get("cj"))).append("；");
                }
                sb.append("\n");
            }
            Map<String, Object> comps = (Map<String, Object>) d.get("companions");
            if (comps != null) {
                sb.append("共餐伙伴（孤独就餐信号，同餐厅±2分钟共现≥3天为稳定饭友）：稳定饭友 ")
                  .append(comps.get("stable")).append(" 人，有共餐陪伴的天数 ").append(comps.get("companyDays")).append(" 天");
                List<Map<String, Object>> top = (List<Map<String, Object>>) comps.get("top");
                if (top != null && !top.isEmpty()) {
                    sb.append("，高频饭友：");
                    for (int i = 0; i < Math.min(top.size(), 4); i++) {
                        Map<String, Object> t = top.get(i);
                        sb.append(nz(t.get("name"))).append("(").append(t.get("days")).append("天)；");
                    }
                }
                sb.append("\n");
            }
        } else {
            sb.append("学生近").append(win).append("天数据如下（分位=同学院同年级单顿均价相对位置，数字越小越省）：\n");
        }
        List<Map<String, Object>> trend = (List<Map<String, Object>>) d.get("consumption");
        int meals = 0; double spend = 0; java.util.List<String> weeks = new java.util.ArrayList<>();
        if (trend != null) {
            for (Map<String, Object> t : trend) {
                int m = ((Number) t.get("meals")).intValue();
                double a = ((Number) t.get("amt")).doubleValue();
                meals += m; spend += a; weeks.add(String.valueOf(Math.round(a)));
            }
        }
        /* 学业视图不查消费：无消费/覆盖数据时整段跳过，避免"0 顿/未统计"噪音 */
        if (d.get("consumption") != null || d.get("coverDays") != null) {
            sb.append(consumptionLineText(meals, spend,
                    d.get("coverDays") instanceof Number ? ((Number) d.get("coverDays")).intValue() : null,
                    win, (String) d.get("consEnd"), (String) d.get("dormEnd")));
            if (safePct >= 0) sb.append("，消费分位 P").append(safePct);
            if (safeLevel != null) sb.append("，档位 ").append("hi".equals(safeLevel) ? "红(高关注)" : "mid".equals(safeLevel) ? "黄(中关注)" : "绿(观察)");
            sb.append("。\n");
            if (!weeks.isEmpty()) sb.append("周消费金额序列（元）：").append(String.join("、", weeks)).append("。\n");
            if (d.get("maxAmt") != null) sb.append("单笔最大消费 ").append(String.format("%.1f", ((Number) d.get("maxAmt")).doubleValue())).append(" 元。\n");
        }
        if (d.get("leaveDays") != null) {
            sb.append("请假 ").append(d.get("leaveDays")).append(" 天");
            List<Map<String, Object>> lv = (List<Map<String, Object>>) d.get("leaves");
            if (lv != null && !lv.isEmpty()) {
                sb.append("：");
                for (int i = 0; i < Math.min(lv.size(), 8); i++) {
                    sb.append(leaveLineText(lv.get(i)));
                    if (i < Math.min(lv.size(), 8) - 1) sb.append("、");
                }
            }
            sb.append("。\n");
        }
        Map<String, Object> prof = (Map<String, Object>) d.get("profile");
        if (prof != null && !prof.isEmpty()) {
            sb.append("档案：");
            if (nz(prof.get("sy")).length() > 0) sb.append("生源地").append(nz(prof.get("sy"))).append("；");
            if (nz(prof.get("jg")).length() > 0) sb.append("籍贯").append(nz(prof.get("jg"))).append("；");
            if (nz(prof.get("mz")).length() > 0) sb.append("民族").append(nz(prof.get("mz"))).append("；");
            if (nz(prof.get("zz")).length() > 0) sb.append("政治面貌").append(nz(prof.get("zz"))).append("；");
            String cs = nz(prof.get("cs"));
            if (cs.length() >= 4) sb.append("出生").append(cs, 0, 4).append("年；");
            String tx = nz(prof.get("tx"));
            if (tx.length() > 0) sb.append("家庭住址").append(tx, 0, Math.min(tx.length(), 18)).append("；");
            sb.append("\n");
        }
        if (nz(String.valueOf(d.get("dorm"))).length() > 0) sb.append("宿舍：").append(d.get("dorm")).append("。\n");
        sb.append("请生成深度分析。");
        return sb.toString();
    }


    /* ---------- 共用 students 实现 ---------- */

    private Map<String, Object> studentsCommon(JdbcTemplate jt, String scene, String p1, String p2,
            String level, String college, String q, int page, int size) {
        if ("academic".equals(scene)) return academicStudentsImpl(jt, p1, level, college, q, page, size);
        return safetyStudentsImpl(jt, p1, p2, level, college, q, page, size);
    }

    private Map<String, Object> safetyStudentsImpl(JdbcTemplate jt, String s, String e,
            String level, String college, String q, int page, int size) {
        List<String> badDays = badDormDays(jt, s, e);
        String sig =
                "WITH" + DR + "," + screenCte(badDays) + "," + COV + ", agg AS MATERIALIZED (" +
                " SELECT s.xh AS xgh, COUNT(*) FILTER (WHERE s.state = '6') AS raw_no_return," +
                "  COUNT(*) FILTER (WHERE s.state = '6' AND cov.xgh IS NULL) AS no_return," +
                "  COUNT(*) FILTER (WHERE s.state <> '6' AND s.time >= '22:30') AS late" +
                " FROM usr_gxai.t_zhsg_xskq s" +
                " LEFT JOIN cov ON cov.xgh = s.xh AND cov.d = s.date::date" +
                " WHERE s.date >= ? AND s.date < ?" + notInDays(badDays) + " GROUP BY s.xh)," +
                " sig AS (SELECT agg.*, d.xsxm AS name, d.yxmc AS college, d.njmc AS grade," +
                "  CASE WHEN no_return >= 8 THEN 'hi'" +
                "       WHEN no_return >= 3 THEN 'mid' ELSE 'watch' END AS level" +
                " FROM agg JOIN " + D_INLINE + " ON d.xh = agg.xgh WHERE no_return >= 1)";
        return queryStudents(jt, sig, new Object[]{s, e, s, e}, level, college, q, page, size,
                "xgh AS id, name, college, grade, level, no_return AS m1, late AS m2, raw_no_return AS m_raw, (no_return * 2 + late) AS risk_score, (no_return + late) AS score");
    }

    private Map<String, Object> academicStudentsImpl(JdbcTemplate jt, String term,
            String level, String college, String q, int page, int size) {
        String sig =
                "WITH " + academicAggCte() + ", sig AS (SELECT g.*, d.xsxm AS name, d.yxmc AS college, d.njmc AS grade," +
                // watch 口径与 KPI 一致：仅 1 门挂科且均分 <65；其余 1 门挂科的学生不进名单
                "  CASE WHEN fail_cnt >= 3 THEN 'hi' WHEN fail_cnt = 2 THEN 'mid' WHEN avg_score < 65 THEN 'watch' ELSE 'none' END AS level" +
                " FROM g JOIN " + D_INLINE + " ON d.xh = g.xgh WHERE fail_cnt >= 1 AND (fail_cnt >= 2 OR avg_score < 65))";
        return queryStudents(jt, sig, new Object[]{term}, level, college, q, page, size,
                "xgh AS id, name, college, grade, level, fail_cnt AS m1, avg_score AS m2, courses AS score, (fail_cnt * 100 + (100 - COALESCE(avg_score, 100))) AS risk_score");
    }

    private Map<String, Object> mentalStudentsImpl(JdbcTemplate jt, String h1s, String h1e, String h2s, String e, String ds, String de,
            String level, String college, String q, int page, int size) {
        List<String> badDays = badDormDays(jt, ds, de);
        String sig =
                "WITH" + DR + "," + screenCte(badDays) + "," + COV + "," +
                C12 +
                " nr AS MATERIALIZED (SELECT b.xh AS xgh, COUNT(*) AS raw_no_return," +
                "  COUNT(*) FILTER (WHERE cov.xgh IS NULL) AS no_return FROM screen b" +
                "  LEFT JOIN cov ON cov.xgh = b.xh AND cov.d = b.d GROUP BY b.xh)," +
                " keys AS MATERIALIZED (SELECT COALESCE(c1.xgh, c2.xgh, nr.xgh) AS xgh," +
                "  CASE WHEN c1.s1 > 0 THEN ROUND((c1.s1 - COALESCE(c2.s2,0)) / c1.s1 * 100) ELSE 0 END AS drop_pct," +
                "  COALESCE(nr.no_return,0) AS no_return, COALESCE(nr.raw_no_return,0) AS raw_no_return," +
                "  CASE WHEN (CASE WHEN c1.s1 > 0 THEN ROUND((c1.s1 - COALESCE(c2.s2,0)) / c1.s1 * 100) ELSE 0 END) >= 60 AND COALESCE(nr.no_return,0) >= 3 THEN 'hi'" +
                "       WHEN (CASE WHEN c1.s1 > 0 THEN ROUND((c1.s1 - COALESCE(c2.s2,0)) / c1.s1 * 100) ELSE 0 END) >= 60 THEN 'mid'" +
                "       ELSE 'watch' END AS level" +
                " FROM (c1 FULL JOIN c2 ON c1.xgh = c2.xgh) FULL JOIN nr ON nr.xgh = COALESCE(c1.xgh, c2.xgh)" +
                "  WHERE c1.s1 > 0 AND COALESCE(c2.s2,0) < c1.s1 * 0.6)," +
                " sig AS MATERIALIZED (SELECT k.xgh, k.drop_pct, k.no_return, k.raw_no_return, k.level, d.xsxm AS name, d.yxmc AS college, d.njmc AS grade" +
                " FROM keys k JOIN " + D_INLINE + " ON d.xh = k.xgh)";
        // 6 参数特殊处理：手动拼
        String tierFilter = tierFilter(level);
        StringBuilder outer = new StringBuilder(tierFilter);
        boolean hasWhere = outer.length() > 0;
        if (college != null && !college.isEmpty()) {
            outer.append(hasWhere ? " AND" : " WHERE").append(" college = ").append(q(college));
            hasWhere = true;
        }
        if (q != null && !q.trim().isEmpty()) { String t = q.trim().replace("'", "''"); outer.append(hasWhere ? " AND" : " WHERE").append(" (xgh LIKE '%").append(t).append("%' OR name LIKE '%").append(t).append("%')"); }
        int offset = (page - 1) * size;
        // 合并 count+分页：同一重聚合 sig 只跑一次（COUNT(*) OVER() 顺带取总数）；末尾补 id 保证同分翻页稳定。
        Object[] params = new Object[]{ds, de, h1s, h1e, h2s, e};
        List<Map<String, Object>> rows = jt.queryForList(
                sig + " SELECT * FROM (SELECT xgh AS id, name, college, grade, level, drop_pct AS m1, no_return AS m2, raw_no_return AS m_raw, (drop_pct + no_return * 10) AS score, (drop_pct + no_return * 10) AS risk_score, COUNT(*) OVER() AS __total FROM sig" +
                outer + ") ranked ORDER BY CASE level WHEN 'hi' THEN 0 WHEN 'mid' THEN 1 ELSE 2 END, risk_score DESC, id LIMIT " + size + " OFFSET " + offset, params);
        long total;
        if (!rows.isEmpty()) {
            total = ((Number) rows.get(0).get("__total")).longValue();
            for (Map<String, Object> m : rows) m.remove("__total");
        } else {
            Long t = jt.queryForObject("SELECT COUNT(*) FROM (" + sig + " SELECT * FROM sig" + outer + ") t",
                    Long.class, params);
            total = t == null ? 0L : t;
        }
        Map<String, Object> r = new HashMap<>();
        r.put("total", total); r.put("records", rows);
        return r;
    }

    private Map<String, Object> queryStudents(JdbcTemplate jt, String sig, Object[] params,
            String level, String college, String q, int page, int size, String selectCols) {
        String tierFilter = tierFilter(level);
        StringBuilder outer = new StringBuilder(tierFilter);
        boolean hasWhere = outer.length() > 0;
        if (college != null && !college.isEmpty()) {
            outer.append(hasWhere ? " AND" : " WHERE").append(" college = ").append(q(college));
            hasWhere = true;
        }
        if (q != null && !q.trim().isEmpty()) {
            String t = q.trim().replace("'", "''");
            outer.append(hasWhere ? " AND" : " WHERE").append(" (xgh LIKE '%").append(t).append("%' OR name LIKE '%").append(t).append("%')");
        }
        int offset = (page - 1) * size;
        // 合并 count+分页：同一重聚合 sig 只跑一次（COUNT(*) OVER() 顺带取总数）；末尾补 id 保证同分翻页稳定。
        List<Map<String, Object>> rows = jt.queryForList(
                sig + " SELECT * FROM (SELECT " + selectCols + ", COUNT(*) OVER() AS __total FROM sig" + outer + ") ranked" +
                " ORDER BY CASE level WHEN 'hi' THEN 0 WHEN 'mid' THEN 1 ELSE 2 END, COALESCE(risk_score, score) DESC, id LIMIT " + size + " OFFSET " + offset, params);
        long total;
        if (!rows.isEmpty()) {
            total = ((Number) rows.get(0).get("__total")).longValue();
            for (Map<String, Object> m : rows) m.remove("__total");
        } else {
            Long t = jt.queryForObject("SELECT COUNT(*) FROM (" + sig + " SELECT * FROM sig" + outer + ") t", Long.class, params);
            total = t == null ? 0L : t;
        }
        Map<String, Object> r = new HashMap<>();
        r.put("total", total); r.put("records", rows);
        return r;
    }

    private static String tierFilter(String level) {
        if ("hi".equals(level)) return " WHERE level = 'hi'";
        if ("mid".equals(level)) return " WHERE level = 'mid'";
        if ("watch".equals(level)) return " WHERE level = 'watch'";
        return "";
    }

    private static String q(String v) { return "'" + v.replace("'", "''") + "'"; }

    private LocalDate latestConsumptionDate(JdbcTemplate jt) {
        String d = jt.queryForObject("SELECT (MAX(zdsdzzsj) + interval '8 hour')::date::text FROM usr_gxai.t_ykt_jkb", String.class);
        return d != null ? LocalDate.parse(d) : LocalDate.now().minusDays(1);
    }
}
