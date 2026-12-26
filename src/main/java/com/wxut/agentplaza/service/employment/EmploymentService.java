package com.wxut.agentplaza.service.employment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.form.FormLlmService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 智慧就业：学生画像（数仓只读）+ 就业意向 + 岗位匹配推荐。
 * 匹配三步：规则硬过滤（城市/学历/专业关键词）→ LLM 精排（分+理由+短板）→ top N。
 * 画像只用「专业/年级/成绩」，不触碰消费/门禁/请假/处分等行为数据。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmploymentService {

    private final SysConfigService configService;
    private final FormLlmService llm;
    private final javax.sql.DataSource dataSource;

    private static final ObjectMapper OM = new ObjectMapper();
    private static final Pattern MAJOR_SUFFIX = Pattern.compile("_[^_]*$");

    /* ---------------- 数仓只读画像 ---------------- */

    private Connection pg() throws Exception {
        String url = "jdbc:postgresql://210.28.144.245:5432/postgres";
        String user = "postgres", pwd = "";
        try { url = nz(configService.getByKey("employment.warehouse.url").getConfigValue(), url); } catch (Exception ignore) {}
        try { user = nz(configService.getByKey("employment.warehouse.user").getConfigValue(), user); } catch (Exception ignore) {}
        try { pwd = nz(configService.getByKey("employment.warehouse.password").getConfigValue(), pwd); } catch (Exception ignore) {}
        Class.forName("org.postgresql.Driver"); // 共享容器下必须显式加载
        java.util.Properties p = new java.util.Properties();
        p.setProperty("user", user);
        p.setProperty("password", pwd);
        p.setProperty("options", "-c default_transaction_read_only=on"); // 只读铁律
        Connection c = DriverManager.getConnection(url, p);
        try {
            try (Statement st = c.createStatement()) {
                st.execute("SET search_path TO public");
                st.execute("SET statement_timeout = '8s'");
            }
            return c;
        } catch (Exception e) {
            // 初始化失败也必须关闭连接，避免泄漏占用数据库连接
            try { c.close(); } catch (Exception ignore) {}
            throw e;
        }
    }

    /** 按学号取学生画像：遍历各学院学生基本信息表；只取非敏感字段 */
    public Map<String, Object> profile(String studentNo) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (studentNo == null || studentNo.isEmpty()) return out;
        try (Connection c = pg()) {
            List<String> tables = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema='public' AND table_name LIKE '学生基本信息%'")) {
                ResultSet rs = ps.executeQuery();
                while (rs.next()) tables.add(rs.getString(1));
            }
            for (String tb : tables) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT \"学号\",\"姓名\",\"性别\",\"年级\",\"学院\",\"班级\",\"专业名称\",\"生源地\" FROM \"" + tb + "\" WHERE \"学号\"=? LIMIT 1")) {
                    ps.setString(1, studentNo);
                    ResultSet rs = ps.executeQuery();
                    if (rs.next()) {
                        out.put("studentNo", rs.getString(1));
                        out.put("name", rs.getString(2));
                        out.put("gender", rs.getString(3));
                        out.put("grade", rs.getString(4));
                        out.put("college", rs.getString(5));
                        out.put("className", rs.getString(6));
                        out.put("major", cleanMajor(rs.getString(7)));
                        out.put("origin", rs.getString(8));
                        break;
                    }
                } catch (Exception ignore) {}
            }
            // 成绩摘要（GPA 均值/挂科数，表名 学生成绩信息_学院；字段以实际为准，容错）
            if (out.containsKey("college")) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='public' AND table_name=? ")) {
                    ps.setString(1, "学生成绩信息_" + out.get("college"));
                    ResultSet rs = ps.executeQuery();
                    if (rs.next() && rs.getInt(1) > 0) {
                        try (PreparedStatement ps2 = c.prepareStatement(
                                "SELECT COUNT(*), AVG(\"总成绩\") FROM \"学生成绩信息_" + out.get("college") + "\" WHERE \"学号\"=?")) {
                            ps2.setString(1, studentNo);
                            ResultSet r2 = ps2.executeQuery();
                            if (r2.next()) {
                                out.put("courseCount", r2.getInt(1));
                                double avg = r2.getDouble(2);
                                if (!r2.wasNull() && avg > 0) out.put("avgScore", Math.round(avg * 10) / 10.0);
                            }
                        } catch (Exception ignore) {}
                    }
                } catch (Exception ignore) {}
            }
        } catch (Exception e) {
            log.warn("就业：画像查询失败 {}: {}", studentNo, e.getMessage());
        }
        return out;
    }

    /** 「机械制造及自动化_高中」→「机械制造及自动化」 */
    static String cleanMajor(String m) {
        if (m == null) return null;
        return MAJOR_SUFFIX.matcher(m.trim()).replaceAll("");
    }

    /* ---------------- 意向 ---------------- */

    public Map<String, Object> getIntent(String studentNo) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT city, industry, job_keywords, salary_expect, job_type FROM student_intent WHERE student_no=?")) {
            ps.setString(1, studentNo);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("city", rs.getString(1));
                m.put("industry", rs.getString(2));
                m.put("jobKeywords", rs.getString(3));
                m.put("salaryExpect", rs.getObject(4));
                m.put("jobType", rs.getString(5));
                return m;
            }
        } catch (Exception e) { log.warn("就业：读取意向失败 {}: {}", studentNo, e.getMessage()); }
        return null;
    }

    public void saveIntent(String studentNo, Map<String, Object> body) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO student_intent (student_no, city, industry, job_keywords, salary_expect, job_type, updated_at) VALUES (?,?,?,?,?,?,NOW()) " +
                             "ON DUPLICATE KEY UPDATE city=VALUES(city), industry=VALUES(industry), job_keywords=VALUES(job_keywords), salary_expect=VALUES(salary_expect), job_type=VALUES(job_type), updated_at=NOW()")) {
            ps.setString(1, studentNo);
            ps.setString(2, str(body.get("city")));
            ps.setString(3, str(body.get("industry")));
            ps.setString(4, str(body.get("jobKeywords")));
            Object se = body.get("salaryExpect");
            if (se == null || "".equals(se)) ps.setNull(5, Types.INTEGER); else ps.setInt(5, Integer.parseInt(String.valueOf(se)));
            String jt = str(body.get("jobType"));
            ps.setString(6, jt == null || jt.isEmpty() ? "any" : jt);
            ps.executeUpdate();
        } catch (Exception e) { throw new IllegalStateException("保存意向失败：" + e.getMessage()); }
    }

    /* ---------------- 匹配推荐 ---------------- */

    /** 规则硬过滤：城市 + 专业关键词宽匹配 + 排学历过高；返回候选（上限 40） */
    public List<Map<String, Object>> filter(String major, Map<String, Object> intent) {
        List<String> cityList = splitList(str(intent == null ? null : intent.get("city")));
        List<String> kw = majorKeywords(major);
        StringBuilder sql = new StringBuilder(
                "SELECT id, title, company, city, salary_text, edu_req, major_hint, skills, hire_count, url, source " +
                        "FROM job_post WHERE status='active' AND edu_req NOT LIKE '%博士%'");
        List<Object> args = new ArrayList<>();
        if (!cityList.isEmpty()) {
            sql.append(" AND (");
            for (int i = 0; i < cityList.size(); i++) {
                if (i > 0) sql.append(" OR ");
                sql.append("city LIKE ?");
                args.add("%" + cityList.get(i) + "%");
            }
            sql.append(" OR city LIKE '%江苏省%')"); // 省级兜底
        }
        // 专业相关性硬过滤：至少命中一个专业关键词（major_hint / title / skills）——去掉 LLM 精排后，由规则保证"推荐必与专业相关"
        if (!kw.isEmpty()) {
            sql.append(" AND (");
            for (int i = 0; i < kw.size(); i++) {
                if (i > 0) sql.append(" OR ");
                sql.append("major_hint LIKE ? OR title LIKE ? OR skills LIKE ?");
                args.add("%" + kw.get(i) + "%");
                args.add("%" + kw.get(i) + "%");
                args.add("%" + kw.get(i) + "%");
            }
            sql.append(")");
        }
        // 排序：意向城市命中 → 专业关键词命中 → 招聘人数/新鲜度
        StringBuilder order = new StringBuilder();
        if (!cityList.isEmpty()) {
            order.append("(CASE WHEN ");
            for (int i = 0; i < cityList.size(); i++) {
                if (i > 0) order.append(" OR ");
                order.append("city LIKE ?");
                args.add("%" + cityList.get(i) + "%");
            }
            order.append(" THEN 1 ELSE 0 END) DESC, ");
        }
        if (!kw.isEmpty()) {
            order.append("(CASE WHEN ");
            for (int i = 0; i < kw.size(); i++) {
                if (i > 0) order.append(" OR ");
                order.append("major_hint LIKE ? OR title LIKE ?");
                args.add("%" + kw.get(i) + "%");
                args.add("%" + kw.get(i) + "%");
            }
            order.append(" THEN 1 ELSE 0 END) DESC, ");
        }
        sql.append(" ORDER BY ").append(order).append("(hire_count IS NULL), hire_count DESC, publish_date DESC LIMIT 40");
        return queryJobs(sql.toString(), args);
    }

    private List<Map<String, Object>> queryJobs(String sql, List<Object> args) {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.size(); i++) ps.setObject(i + 1, args.get(i));
            ResultSet rs = ps.executeQuery();
            ResultSetMetaData md = rs.getMetaData();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) row.put(md.getColumnLabel(i), rs.getObject(i));
                out.add(row);
            }
        } catch (Exception e) { log.warn("就业：岗位查询失败：{}", e.getMessage()); }
        return out;
    }

    /** 快速推荐：仅规则过滤+规则分（不调大模型）——对话首屏先出卡，随后再用 LLM 精排替换 */
    public List<Map<String, Object>> quickRank(String studentNo) {
        Map<String, Object> profile = profile(studentNo);
        Map<String, Object> intent = getIntent(studentNo);
        String major = str(profile.get("major"));
        List<Map<String, Object>> cand = filter(major, intent);
        if (cand.isEmpty()) return cand;
        List<Map<String, Object>> top = cand.size() > 12 ? new ArrayList<>(cand.subList(0, 12)) : cand;
        return ruleRank(top, profile, intent);
    }

    /** 完整推荐：过滤 → LLM 精排（失败降级规则分） */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> recommend(String studentNo) {
        Map<String, Object> profile = profile(studentNo);
        Map<String, Object> intent = getIntent(studentNo);
        String major = str(profile.get("major"));
        List<Map<String, Object>> cand = filter(major, intent);
        if (cand.isEmpty()) return cand;
        List<Map<String, Object>> top = cand.size() > 12 ? new ArrayList<>(cand.subList(0, 12)) : cand;
        try {
            String ranked = llmRank(profile, intent, top);
            if (ranked != null && !ranked.isEmpty()) {
                List<Map<String, Object>> merged = new ArrayList<>();
                JsonNode arr = OM.readTree(ranked);
                if (arr.isArray() && arr.size() > 0) {
                    Map<Long, Map<String, Object>> byId = new HashMap<>();
                    for (Map<String, Object> j : top) byId.put(((Number) j.get("id")).longValue(), j);
                    for (JsonNode n : arr) {
                        long jid = n.path("jobId").asLong();
                        Map<String, Object> job = byId.get(jid);
                        if (job == null) continue;
                        Map<String, Object> row = new LinkedHashMap<>(job);
                        row.put("score", n.path("score").asInt(70));
                        row.put("reason", n.path("reason").asText(""));
                        row.put("gaps", n.path("gaps").asText(""));
                        merged.add(row);
                        if (merged.size() >= 10) break;
                    }
                    if (!merged.isEmpty()) return merged;
                }
            }
        } catch (Exception e) {
            log.warn("就业：LLM 精排失败，降级规则分：{}", e.getMessage());
        }
        return ruleRank(top, profile, intent);
    }

    private String llmRank(Map<String, Object> profile, Map<String, Object> intent, List<Map<String, Object>> cand) throws Exception {
        String sys = "你是校园就业匹配助手。依据学生画像与就业意向，对候选岗位逐一给出匹配分(0-100)、推荐理由(不超过25字，须引用学生本人的专业/年级/成绩等事实)、短板提示(不超过20字，具体可补的能力)。不要展开分析过程。"
                + "硬性要求：岗位学历要求明显高于学生层次时给低分；理由不得编造学生数据中不存在的信息。只输出 JSON 数组，形如 [{\"jobId\":1,\"score\":88,\"reason\":\"...\",\"gaps\":\"...\"}]，不要任何其他文字。";
        String user = "学生画像：" + OM.writeValueAsString(profile)
                + "\n就业意向：" + OM.writeValueAsString(intent == null ? Collections.emptyMap() : intent)
                + "\n候选岗位：" + OM.writeValueAsString(cand);
        String raw = llm.chat(sys, user);
        return stripFence(raw);
    }

    /** 去掉 ```json 代码块包裹 */
    static String stripFence(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.startsWith("```")) {
            int i = t.indexOf('\n');
            if (i > 0) t = t.substring(i + 1);
            if (t.endsWith("```")) t = t.substring(0, t.length() - 3);
        }
        int a = t.indexOf('['), b = t.lastIndexOf(']');
        if (a >= 0 && b > a) t = t.substring(a, b + 1);
        return t.trim();
    }

    /** 规则降级：专业命中 + 城市命中 + 招聘人数 */
    private List<Map<String, Object>> ruleRank(List<Map<String, Object>> cand, Map<String, Object> profile, Map<String, Object> intent) {
        String major = str(profile == null ? null : profile.get("major"));
        String grade = str(profile == null ? null : profile.get("grade"));
        List<String> kw = majorKeywords(major);
        List<String> cityList = splitList(str(intent == null ? null : intent.get("city")));
        for (Map<String, Object> j : cand) {
            int score = 60;
            String mh = str(j.get("major_hint")) + str(j.get("title"));
            String hitKw = null;
            for (String k : kw) if (mh.contains(k)) { score += 12; hitKw = k; break; }
            String city = str(j.get("city"));
            String hitCity = null;
            for (String ct : cityList) if (city.contains(ct)) { score += 15; hitCity = ct; break; }
            Object hc = j.get("hire_count");
            if (hc != null) { try { score += Math.min(8, Integer.parseInt(String.valueOf(hc))); } catch (Exception ignore) {} }
            // 事实型推荐理由：只用库里/画像里真实存在的字段拼，不编造
            StringBuilder r = new StringBuilder();
            if (hitKw != null && !major.isEmpty()) {
                r.append("你的专业「").append(major).append("」");
                if (!grade.isEmpty()) r.append("（").append(grade).append("级）");
                r.append("与该岗位方向（").append(hitKw).append("）一致；");
            }
            if (hitCity != null) r.append("工作地「").append(hitCity).append("」在你的意向城市内；");
            String edu = str(j.get("edu_req"));
            if (!edu.isEmpty()) {
                if (edu.contains("硕士") || edu.contains("研究生") || edu.contains("博士")) {
                    // 学历门槛高于高职专科层次：压分并如实提示（此前 LLM 精排承担的"学历过高压分"改由规则承担）
                    score = Math.min(score - 25, 52);
                    r.append("学历要求「").append(edu).append("」，门槛高于高职专科层次，建议优先看专科/本科岗位（本条可作冲刺）");
                } else if (edu.contains("专科") || edu.contains("大专") || edu.contains("不限") || edu.contains("无")) {
                    r.append("学历要求「").append(edu).append("」，与你的层次相符");
                } else {
                    r.append("学历要求「").append(edu).append("」");
                }
            }
            if (r.length() == 0) r.append("岗位方向与你的专业或求职意向有一定关联；");
            r.setLength(r.length() - 1);
            j.put("score", Math.max(20, Math.min(95, score)));
            j.put("reason", r.toString());
            // 短板：直接引用岗位自身的任职要求（学生可提前准备），不编造
            String skills = str(j.get("skills")).replaceAll("\\s+", " ").trim();
            if (skills.length() > 90) skills = skills.substring(0, 90) + "…";
            j.put("gaps", skills.isEmpty() ? "" : "岗位要求（可提前准备）：" + skills);
        }
        cand.sort((a, b) -> ((Integer) b.get("score")) - ((Integer) a.get("score")));
        return cand.size() > 10 ? new ArrayList<>(cand.subList(0, 10)) : cand;
    }

    /* ---------------- 教师端聚合 ---------------- */

    public Map<String, Object> overview(String collegeFilter) {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean scoped = collegeFilter != null && !collegeFilter.trim().isEmpty();
        String college = scoped ? collegeFilter.trim() : null;
        out.put("scope", scoped ? "college" : "all");
        if (scoped) out.put("college", college);
        try (Connection c = dataSource.getConnection()) {
            // 岗位库为全校共享资源：岗位总量 / 来源分布 / 城市分布 TOP 不随学院变化
            out.put("jobTotal", one(c, "SELECT COUNT(*) FROM job_post WHERE status='active'"));
            out.put("jobByCity", rows(c, "SELECT city, COUNT(*) n FROM job_post WHERE status='active' AND city IS NOT NULL GROUP BY city ORDER BY n DESC LIMIT 10"));
            out.put("helpRule", "已使用就业助手、最高匹配分 < 60，或使用后未填意向的学生");
            if (!scoped) {
                out.put("intentTotal", one(c, "SELECT COUNT(*) FROM student_intent"));
                out.put("intentByCity", rows(c, "SELECT city, COUNT(*) n FROM student_intent WHERE city IS NOT NULL AND city<>'' AND city<>'[]' GROUP BY city ORDER BY n DESC LIMIT 10"));
                out.put("recTotal", one(c, "SELECT COUNT(*) FROM rec_result"));
                out.put("helpList", rows(c,
                        "SELECT r.student_no AS studentNo, MAX(r.score) AS topScore, COUNT(*) AS recCount, MAX(r.created_at) AS lastAt"
                                + " FROM rec_result r GROUP BY r.student_no HAVING MAX(r.score) < 60 ORDER BY topScore ASC LIMIT 50"));
                out.put("usedNoIntent", one(c,
                        "SELECT COUNT(DISTINCT r.student_no) FROM rec_result r"
                                + " LEFT JOIN student_intent i ON i.student_no = r.student_no WHERE i.student_no IS NULL"));
                return out;
            }

            // 学院数据范围：学号集合来自数仓学生基本信息表（"学院" 字段），再过滤意向/推荐记录
            Set<String> nos = collegeStudentNos(college);
            out.put("studentTotal", (long) nos.size());

            List<Map<String, Object>> intentRows = filteredRows(c, "SELECT student_no, city FROM student_intent", nos);
            out.put("intentTotal", (long) intentRows.size());
            Map<String, Long> cityCounts = new LinkedHashMap<>();
            Set<String> intentNos = new HashSet<>();
            for (Map<String, Object> r : intentRows) {
                String no = trim(r.get("student_no"));
                if (no != null) intentNos.add(no);
                String city = trim(r.get("city"));
                if (city != null && !"[]".equals(city)) {
                    cityCounts.merge(city, 1L, Long::sum);
                }
            }
            out.put("intentByCity", topCityRows(cityCounts, 10));

            List<Map<String, Object>> recRows = filteredRows(c, "SELECT student_no, score, created_at FROM rec_result", nos);
            out.put("recTotal", (long) recRows.size());
            Map<String, Object[]> agg = new LinkedHashMap<>(); // studentNo -> [maxScore, recCount, lastAt]
            for (Map<String, Object> r : recRows) {
                String no = trim(r.get("student_no"));
                if (no == null) continue;
                Object[] a = agg.get(no);
                if (a == null) { a = new Object[]{null, 0L, null}; agg.put(no, a); }
                a[1] = (Long) a[1] + 1L;
                Object sc = r.get("score");
                if (sc instanceof Number) {
                    double d = ((Number) sc).doubleValue();
                    if (a[0] == null || d > (Double) a[0]) a[0] = d;
                }
                Object ca = r.get("created_at");
                if (ca != null && (a[2] == null || String.valueOf(ca).compareTo(String.valueOf(a[2])) > 0)) a[2] = ca;
            }
            List<Map<String, Object>> helpList = new ArrayList<>();
            long usedNoIntent = 0;
            for (Map.Entry<String, Object[]> en : agg.entrySet()) {
                if (!intentNos.contains(en.getKey())) usedNoIntent++;
                Double top = (Double) en.getValue()[0];
                if (top != null && top < 60) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("studentNo", en.getKey());
                    m.put("topScore", top);
                    m.put("recCount", en.getValue()[1]);
                    m.put("lastAt", en.getValue()[2]);
                    helpList.add(m);
                }
            }
            Collections.sort(helpList, new Comparator<Map<String, Object>>() {
                public int compare(Map<String, Object> a, Map<String, Object> b) {
                    return Double.compare(((Number) a.get("topScore")).doubleValue(), ((Number) b.get("topScore")).doubleValue());
                }
            });
            if (helpList.size() > 50) helpList = new ArrayList<>(helpList.subList(0, 50));
            out.put("helpList", helpList);
            out.put("usedNoIntent", usedNoIntent);
        } catch (Exception e) { log.warn("就业：看板聚合失败：{}", e.getMessage()); }
        return out;
    }

    /** 按学院从数仓学生基本信息表汇总学号（跨学院表遍历，单表失败忽略）。 */
    private Set<String> collegeStudentNos(String college) {
        Set<String> out = new LinkedHashSet<>();
        if (college == null || college.isEmpty()) return out;
        try (Connection c = pg()) {
            List<String> tables = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema='public' AND table_name LIKE '学生基本信息%'")) {
                ResultSet rs = ps.executeQuery();
                while (rs.next()) tables.add(rs.getString(1));
            }
            for (String tb : tables) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT \"学号\" FROM \"" + tb + "\" WHERE \"学院\"=?")) {
                    ps.setString(1, college);
                    ResultSet rs = ps.executeQuery();
                    while (rs.next()) {
                        String no = trim(rs.getString(1));
                        if (no != null) out.add(no);
                    }
                } catch (Exception ignore) {}
            }
        } catch (Exception e) { log.warn("就业：学院学号集合查询失败 {}: {}", college, e.getMessage()); }
        return out;
    }

    /** 按学号集合过滤查询（分块 IN，避免超长 SQL）。 */
    private List<Map<String, Object>> filteredRows(Connection c, String baseSql, Set<String> nos) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (nos == null || nos.isEmpty()) return out;
        List<String> all = new ArrayList<>(nos);
        for (int i = 0; i < all.size(); i += 400) {
            List<String> chunk = all.subList(i, Math.min(all.size(), i + 400));
            StringBuilder in = new StringBuilder();
            for (int j = 0; j < chunk.size(); j++) {
                if (j > 0) in.append(',');
                in.append('?');
            }
            String sql = baseSql + " WHERE student_no IN (" + in + ")";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int j = 0; j < chunk.size(); j++) ps.setString(j + 1, chunk.get(j));
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData md = rs.getMetaData();
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int k = 1; k <= md.getColumnCount(); k++) row.put(md.getColumnLabel(k), rs.getObject(k));
                        out.add(row);
                    }
                }
            } catch (Exception ignore) {}
        }
        return out;
    }

    private List<Map<String, Object>> topCityRows(Map<String, Long> counts, int limit) {
        List<Map.Entry<String, Long>> es = new ArrayList<>(counts.entrySet());
        es.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < es.size() && i < limit; i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("city", es.get(i).getKey());
            m.put("n", es.get(i).getValue());
            out.add(m);
        }
        return out;
    }

    private static String trim(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }

    /** 意向卡选项：城市取自真实岗位库（活跃岗位 TOP）；无数据时前端回退默认选项 */
    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        try (Connection c = dataSource.getConnection()) {
            List<String> cities = new ArrayList<>();
            for (Map<String, Object> r : rows(c,
                    "SELECT city, COUNT(*) n FROM job_post WHERE status='active' AND city IS NOT NULL AND city<>'' GROUP BY city ORDER BY n DESC LIMIT 20")) {
                String city = shortCity(str(r.get("city")));
                if (city != null && !city.isEmpty() && !cities.contains(city)) cities.add(city);
                if (cities.size() >= 6) break;
            }
            out.put("cities", cities);
            out.put("jobTotal", one(c, "SELECT COUNT(*) FROM job_post WHERE status='active'"));
        } catch (Exception e) { log.warn("就业：meta 查询失败：{}", e.getMessage()); }
        return out;
    }

    /** 城市名归一化：「江苏省南京市」→「南京」；直辖市取前两字；无省级前缀的原样返回 */
    static String shortCity(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return s;
        if (s.matches("^(北京|天津|上海|重庆).*")) return s.substring(0, 2);
        s = s.replaceAll("^(河北|山西|辽宁|吉林|黑龙江|江苏|浙江|安徽|福建|江西|山东|河南|湖北|湖南|广东|广西|海南|四川|贵州|云南|陕西|甘肃|青海|内蒙古|西藏|宁夏|新疆)(省|市|自治区|壮族自治区|回族自治区|维吾尔自治区)?", "");
        s = s.replaceAll("市$", "");
        return s.isEmpty() ? raw.trim() : s;
    }

    private long one(Connection c, String sql) {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (Exception e) { return 0L; }
    }

    private List<Map<String, Object>> rows(Connection c, String sql) {
        List<Map<String, Object>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData md = rs.getMetaData();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) row.put(md.getColumnLabel(i), rs.getObject(i));
                out.add(row);
            }
        } catch (Exception ignore) {}
        return out;
    }

    /* ---------------- 工具 ---------------- */

    /** 专业 → 关键词：按连接词切段 + 前缀词（"机械制造及自动化"→["机械制造","自动化","机械"]） */
    static List<String> majorKeywords(String major) {
        List<String> out = new ArrayList<>();
        if (major == null || major.isEmpty()) return out;
        String m = major.replaceAll("[()（）]", "");
        for (String seg : m.split("[、,，/\\s及与和]+")) {
            if (seg.length() >= 2) out.add(seg);
        }
        if (!out.isEmpty()) {
            String first = out.get(0);
            if (first.length() > 2) out.add(first.substring(0, 2)); // 前缀词（"机械"）
        }
        // 专业大类 → 岗位通用词扩展（岗位库以"工程/技术/销售/软件"等通用词命名，避免专业全名匹配为零）
        java.util.List<String> ext = new java.util.ArrayList<>();
        if (m.contains("物联网") || m.contains("计算机") || m.contains("软件") || m.contains("通信") || m.contains("网络") || m.contains("信息"))
            ext.addAll(java.util.Arrays.asList("软件", "开发", "技术", "信息", "工程"));
        if (m.contains("机械") || m.contains("机电") || m.contains("制造") || m.contains("数控") || m.contains("模具"))
            ext.addAll(java.util.Arrays.asList("机械", "装备", "制造", "技术", "工艺"));
        if (m.contains("营销") || m.contains("市场") || m.contains("商务") || m.contains("管理") || m.contains("物流"))
            ext.addAll(java.util.Arrays.asList("市场", "销售", "运营", "商务", "管理"));
        if (m.contains("会计") || m.contains("财务") || m.contains("金融")) ext.addAll(java.util.Arrays.asList("会计", "财务", "审计", "金融"));
        if (m.contains("旅游") || m.contains("酒店") || m.contains("会展")) ext.addAll(java.util.Arrays.asList("旅游", "酒店", "服务", "运营"));
        if (m.contains("艺术") || m.contains("设计") || m.contains("视觉") || m.contains("广告")) ext.addAll(java.util.Arrays.asList("设计", "美工", "视觉", "运营"));
        if (m.contains("汽车") || m.contains("车辆")) ext.addAll(java.util.Arrays.asList("汽车", "车辆", "机电", "维修"));
        if (m.contains("集成") || m.contains("电子") || m.contains("半导体") || m.contains("电气")) ext.addAll(java.util.Arrays.asList("电子", "集成电路", "半导体", "电气", "工艺"));
        for (String e : ext) if (!out.contains(e)) out.add(e);
        return out.size() > 8 ? new ArrayList<>(out.subList(0, 8)) : out;
    }

    static List<String> splitList(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.isEmpty() || "[]".equals(s)) return out;
        String t = s.replace("[", "").replace("]", "").replace("\"", "");
        for (String x : t.split("[,，、\\s]+")) if (!x.isEmpty() && !"不限".equals(x)) out.add(x);
        return out;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static String nz(String v, String d) { return v == null || v.isEmpty() ? d : v; }
}
