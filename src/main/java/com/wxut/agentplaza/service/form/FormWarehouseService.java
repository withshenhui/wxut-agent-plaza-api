package com.wxut.agentplaza.service.form;

import com.wxut.agentplaza.service.CollegeSyncService;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.impl.CollegeSyncServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 智能填报-教师数据仓访问（usr_gxai.datav，只读）。
 * 查询口径与 mcp-wxut-main 教师线工具保持一致（CDC 快照排除 dke_op_type='d'）。
 * 数仓不可达/未命中本人时返回空档案并显式标记，绝不回落到演示或他人数据。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FormWarehouseService {

    private final SysConfigService configService;
    private final CollegeSyncService collegeSync;

    private static final String DEFAULT_URL = "jdbc:postgresql://210.28.145.81:5431/datav";
    private static final String DEFAULT_USER = "usr_gxai";
    private static final String DEFAULT_PASS = "WXit@2026";
    private static final String SCHEMA = "usr_gxai.";

    /** 失败降级窗口：60s 内不再反复连数仓 */
    private volatile long degradedUntil = 0L;

    private static final Map<String, String> ZC_INFER = new LinkedHashMap<>();
    private static final Map<String, String> RYZT = new LinkedHashMap<>();
    private static final Map<String, String> GENDER = new LinkedHashMap<>();
    private static final Map<String, String> XL_INFER = new LinkedHashMap<>();
    private static final Map<String, String> XW_INFER = new LinkedHashMap<>();
    private static final Map<String, String> KHJG_INFER = new LinkedHashMap<>();
    private static final Map<String, String> ZZ_INFER = new LinkedHashMap<>();
    private static final Map<String, String> HY_INFER = new LinkedHashMap<>();
    private static final Map<String, String> JK_INFER = new LinkedHashMap<>();
    /** GB/T 3304 民族名称（下标=两位民族代码） */
    private static final String[] MZ_NAMES = { "", "汉族", "蒙古族", "回族", "藏族", "维吾尔族", "苗族", "彝族", "壮族", "布依族",
            "朝鲜族", "满族", "侗族", "瑶族", "白族", "土家族", "哈尼族", "哈萨克族", "傣族", "黎族",
            "傈僳族", "佤族", "畲族", "高山族", "拉祜族", "水族", "东乡族", "纳西族", "景颇族", "柯尔克孜族",
            "土族", "达斡尔族", "仫佬族", "羌族", "布朗族", "撒拉族", "毛南族", "仡佬族", "锡伯族", "阿昌族",
            "普米族", "塔吉克族", "怒族", "乌孜别克族", "俄罗斯族", "鄂温克族", "德昂族", "保安族", "裕固族",
            "京族", "塔塔尔族", "独龙族", "鄂伦春族", "赫哲族", "门巴族", "珞巴族", "基诺族" };

    static {
        ZC_INFER.put("011", "教授"); ZC_INFER.put("012", "副教授"); ZC_INFER.put("013", "讲师");
        ZC_INFER.put("014", "助教"); ZC_INFER.put("082", "高级工程师"); ZC_INFER.put("083", "工程师");
        ZC_INFER.put("071", "教授级高级实验师"); ZC_INFER.put("072", "高级实验师");
        ZC_INFER.put("073", "实验师"); ZC_INFER.put("074", "助理实验师");
        ZC_INFER.put("081", "教授级高级工程师"); ZC_INFER.put("084", "助理工程师");
        RYZT.put("on", "在岗"); RYZT.put("quit", "离职"); RYZT.put("retire", "退休");
        GENDER.put("1", "男"); GENDER.put("2", "女");
        XL_INFER.put("11", "博士研究生"); XL_INFER.put("12", "硕士研究生"); XL_INFER.put("14", "硕士研究生");
        XL_INFER.put("15", "第二学士学位");
        XL_INFER.put("21", "大学本科"); XL_INFER.put("31", "大学专科");
        XL_INFER.put("41", "中等专科"); XL_INFER.put("61", "高中"); XL_INFER.put("71", "初中"); XL_INFER.put("81", "小学");
        // 数仓 T_EDU_DEGREE 实测：2=博士、3=硕士、4=学士；0=无；3 位码首位 2/3/4 为对应专业学位
        XW_INFER.put("0", "无"); XW_INFER.put("2", "博士"); XW_INFER.put("3", "硕士"); XW_INFER.put("4", "学士");
        KHJG_INFER.put("01", "优秀"); KHJG_INFER.put("02", "合格"); KHJG_INFER.put("03", "基本合格");
        HY_INFER.put("1", "未婚"); HY_INFER.put("2", "已婚"); HY_INFER.put("3", "初婚"); HY_INFER.put("4", "再婚");
        HY_INFER.put("5", "复婚"); HY_INFER.put("6", "丧偶"); HY_INFER.put("7", "离婚"); HY_INFER.put("8", "未说明");
        JK_INFER.put("1", "健康");
        ZZ_INFER.put("01", "中共党员"); ZZ_INFER.put("02", "中共预备党员"); ZZ_INFER.put("03", "共青团员");
        ZZ_INFER.put("04", "民革党员"); ZZ_INFER.put("05", "民盟盟员"); ZZ_INFER.put("06", "民建会员");
        ZZ_INFER.put("07", "民进会员"); ZZ_INFER.put("08", "农工党党员"); ZZ_INFER.put("09", "致公党党员");
        ZZ_INFER.put("10", "九三学社社员"); ZZ_INFER.put("11", "台盟盟员"); ZZ_INFER.put("12", "无党派人士");
        ZZ_INFER.put("13", "群众");
    }

    private String cfg(String key, String dft) {
        try {
            String v = configService.getByKey(key).getConfigValue();
            return (v == null || v.trim().isEmpty()) ? dft : v.trim();
        } catch (Exception e) {
            return dft;
        }
    }

    private boolean degraded() {
        return System.currentTimeMillis() < degradedUntil;
    }

    private Connection conn() throws Exception {
        // 共享 Tomcat 下驱动 jar 在 webapp 类加载器里，DriverManager 的 ServiceLoader 扫描不可达，必须显式加载
        Class.forName("org.postgresql.Driver");
        Properties p = new Properties();
        p.setProperty("user", cfg("formagent.warehouse.user", DEFAULT_USER));
        p.setProperty("password", cfg("formagent.warehouse.password", DEFAULT_PASS));
        p.setProperty("options", "-c default_transaction_read_only=on");
        Connection c = DriverManager.getConnection(cfg("formagent.warehouse.url", DEFAULT_URL), p);
        try {
            try (PreparedStatement st = c.prepareStatement("SET statement_timeout = '8s'")) {
                st.execute();
            }
            return c;
        } catch (Exception e) {
            // 初始化失败也必须关闭连接，避免挤占数仓角色的有限连接配额
            try { c.close(); } catch (Exception ignore) {}
            throw e;
        }
    }

    private static String s(ResultSet rs, String col) throws Exception {
        String v = rs.getString(col);
        return v == null ? "" : v.trim();
    }

    // ================= 对外 API =================

    /** 按姓名/工号检索教师（返回列表：zgh/xm/gender/zc/status/关键字段摘要） */
    public List<Map<String, Object>> searchTeachers(String keyword) {
        String kw = keyword == null ? "" : keyword.trim();
        if (degraded()) return new ArrayList<>();
        try (Connection c = conn()) {
            PreparedStatement ps = c.prepareStatement(
                    "SELECT zgh, xm, xbdm, nl, zyjszwdm, ryzt FROM " + SCHEMA + "t_jzg " +
                    "WHERE dke_op_type <> 'd' AND (zgh LIKE ? OR xm LIKE ?) " +
                    "ORDER BY (ryzt='on') DESC, zgh LIMIT 20");
            ps.setString(1, "%" + kw + "%");
            ps.setString(2, "%" + kw + "%");
            ResultSet rs = ps.executeQuery();
            List<Map<String, Object>> out = new ArrayList<>();
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("zgh", s(rs, "zgh"));
                m.put("name", s(rs, "xm"));
                m.put("gender", GENDER.getOrDefault(s(rs, "xbdm"), s(rs, "xbdm")));
                m.put("age", (Object) rs.getObject("nl"));
                m.put("zc", zcLabel(s(rs, "zyjszwdm")));
                m.put("status", RYZT.getOrDefault(s(rs, "ryzt"), s(rs, "ryzt")));
                out.add(m);
            }
            return out;
        } catch (Exception e) {
            markDegraded(e);
            return new ArrayList<>();
        }
    }

    /** 教师 360 档案：返回以规范字段 key 索引的事实数据（含叙述所需的原始事实）。
     *  失败语义：数仓不可达/未命中本人时返回空档案并带 _down/_nomatch 标记，
     *  绝不回落到任何演示或他人数据（本人考核表不能出现别人的信息）。 */
    public Map<String, Object> getProfile(String zgh, String name) {
        if (zgh == null || zgh.trim().isEmpty()) zgh = "";
        if (degraded()) return emptyProfile(zgh, name, true, false);
        try (Connection c = conn()) {
            String id = zgh;
            String nm = name == null ? "" : name.trim();
            if (id.isEmpty()) {
                PreparedStatement ps = c.prepareStatement(
                        "SELECT zgh FROM " + SCHEMA + "t_jzg WHERE dke_op_type <> 'd' AND xm = ? " +
                        "ORDER BY (ryzt='on') DESC LIMIT 2");
                ps.setString(1, nm);
                ResultSet rs = ps.executeQuery();
                if (!rs.next()) return emptyProfile("", nm, false, true);
                id = s(rs, "zgh");
                if (rs.next()) return emptyProfile("", nm, false, true);
            }
            try {
                return loadProfile(c, id);
            } catch (IllegalStateException e) {
                // 工号未命中属正常业务结果，不进入降级窗口
                return emptyProfile(id, name, false, true);
            }
        } catch (Exception e) {
            markDegraded(e);
            return emptyProfile(zgh, name, true, false);
        }
    }

    /** 空档案：保留 zgh/name 供前端展示，其余键缺省为空 */
    private Map<String, Object> emptyProfile(String zgh, String name, boolean down, boolean nomatch) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("zgh", zgh == null ? "" : zgh);
        p.put("name", name == null ? "" : name);
        p.put("_fallback", down || nomatch);
        p.put("_down", down);
        p.put("_nomatch", nomatch);
        return p;
    }

    private Map<String, Object> loadProfile(Connection c, String zgh) throws Exception {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("zgh", zgh);
        p.put("_fallback", false);
        // 主表
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT xm, xbdm, nl, csrq::date csrq, mzdm, zzmmdm, hyzkdm, jkzkdm, zyjszwdm, ryzt, cjgzrq::date cjgzrq, " +
                "sjhm, lxdh, dzxx, bmdm " +
                "FROM " + SCHEMA + "t_jzg WHERE zgh = ? AND dke_op_type <> 'd' LIMIT 1")) {
            ps.setString(1, zgh);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) throw new IllegalStateException("未找到工号 " + zgh);
            p.put("name", s(rs, "xm"));
            p.put("gender", GENDER.getOrDefault(s(rs, "xbdm"), s(rs, "xbdm")));
            p.put("age", (Object) rs.getObject("nl"));
            java.sql.Date birth = rs.getDate("csrq");
            p.put("birth", birth == null ? "" : DateTimeFormatter.ofPattern("yyyy-MM").format(birth.toLocalDate()));
            p.put("mz", mzLabel(s(rs, "mzdm")));
            p.put("zz", ZZ_INFER.getOrDefault(s(rs, "zzmmdm"), ""));
            p.put("hy", HY_INFER.getOrDefault(s(rs, "hyzkdm"), ""));
            p.put("jk", JK_INFER.getOrDefault(s(rs, "jkzkdm"), ""));
            p.put("zc", zcLabel(s(rs, "zyjszwdm")));
            p.put("status", RYZT.getOrDefault(s(rs, "ryzt"), s(rs, "ryzt")));
            java.sql.Date since = rs.getDate("cjgzrq");
            p.put("since", since == null ? "" : DateTimeFormatter.ofPattern("yyyy-MM").format(since.toLocalDate()));
            // 本人联系方式与学院归属（仅本人填报档案返回；searchTeachers 不返回这些列）
            p.put("phone", pickPhone(s(rs, "sjhm"), s(rs, "lxdh")));
            p.put("email", s(rs, "dzxx"));
            String bmdm = s(rs, "bmdm");
            String college = CollegeSyncServiceImpl.collegeNameByBmdm(bmdm);
            if (college == null) {
                try {
                    college = collegeSync.detectCollegeName(zgh);
                } catch (Exception ignore) {
                    college = null;
                }
            }
            if ("__INFO_CENTER__".equals(college)) college = "信息化与数据服务中心";
            else if (college != null) college = CollegeSyncServiceImpl.collegeNameOf(college);
            p.put("college", college == null ? "" : college);
        }
        // 学历学位（最高学历 = 学历码最小；同码取结束时间最近，避免多条记录随机取）
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT xl, xwm, sxzy, bsyxxhdw, jssj::date jssj, xwsyrq::date xwsyrq FROM " + SCHEMA + "t_jzg_xlxw " +
                "WHERE jsgh = ? AND dke_op_type <> 'd' AND xl IS NOT NULL ORDER BY xl ASC, jssj DESC NULLS LAST LIMIT 1")) {
            ps.setString(1, zgh);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                p.put("xl", XL_INFER.getOrDefault(s(rs, "xl"), "代码" + s(rs, "xl")));
                p.put("xw", xwLabel(s(rs, "xwm")));
                String zy = s(rs, "sxzy");
                if (zy.isEmpty()) {
                    try (PreparedStatement ps2 = c.prepareStatement(
                            "SELECT sxzy FROM " + SCHEMA + "t_jzg_xlxw WHERE jsgh = ? AND dke_op_type <> 'd' " +
                            "AND sxzy IS NOT NULL AND trim(sxzy) <> '' ORDER BY xl ASC, jssj DESC NULLS LAST LIMIT 1")) {
                        ps2.setString(1, zgh);
                        ResultSet r2 = ps2.executeQuery();
                        if (r2.next()) zy = s(r2, "sxzy");
                    }
                }
                p.put("zy", zy);
                p.put("xx", s(rs, "bsyxxhdw"));
                java.sql.Date d = rs.getDate("jssj");
                if (d == null) d = rs.getDate("xwsyrq");
                p.put("xwTime", d == null ? "" : DateTimeFormatter.ofPattern("yyyy-MM").format(d.toLocalDate()));
            }
        }
        String nm = (String) p.get("name");
        // 论文
        p.put("lwF", count(c, "SELECT count(*) FROM " + SCHEMA + "t_kyxt_lw WHERE dyzzgh = ? AND dke_op_type <> 'd'", zgh));
        // 论文作者表外键是 lw.lwzj（非 l.wid）；作者工号 dyzzdm；无名作者仅在全校姓名唯一时按姓名兜底
        p.put("lwA", count(c, "SELECT count(DISTINCT l.wid) FROM " + SCHEMA + "t_kyxt_lw l WHERE l.dke_op_type <> 'd' AND " +
                "(l.dyzzgh = ? OR EXISTS (SELECT 1 FROM " + SCHEMA + "t_kyxt_kylwzz a WHERE a.lwbh = l.lwzj AND a.dke_op_type <> 'd' " +
                "AND (a.dyzzdm = ? OR (COALESCE(a.dyzzdm,'') = '' AND a.zzxm = ? " +
                "AND (SELECT count(*) FROM " + SCHEMA + "t_jzg j2 WHERE j2.xm = ? AND j2.dke_op_type <> 'd') = 1))))",
                zgh, zgh, nm, nm));
        List<String> lws = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT lwmc, kwmc, fbsj::date fbsj FROM " + SCHEMA + "t_kyxt_lw " +
                "WHERE dyzzgh = ? AND dke_op_type <> 'd' ORDER BY fbsj DESC NULLS LAST LIMIT 3")) {
            ps.setString(1, zgh);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                String t = s(rs, "lwmc");
                if (!s(rs, "kwmc").isEmpty()) t += " · 《" + s(rs, "kwmc") + "》";
                java.sql.Date d = rs.getDate("fbsj");
                if (d != null) t += " · " + DateTimeFormatter.ofPattern("yyyy").format(d.toLocalDate());
                lws.add(t);
            }
        }
        p.put("lws1", lws.size() > 0 ? lws.get(0) : "");
        p.put("lws2", lws.size() > 1 ? lws.get(1) : "");
        p.put("lws3", lws.size() > 2 ? lws.get(2) : "");
        // 专利
        p.put("zlF", count(c, "SELECT count(*) FROM " + SCHEMA + "t_kyxt_zl WHERE dke_op_type <> 'd' AND " +
                "(dyzzjgh = ? OR (dyzz = ? AND COALESCE(dyzzjgh,'') = '' " +
                "AND (SELECT count(*) FROM " + SCHEMA + "t_jzg j2 WHERE j2.xm = ? AND j2.dke_op_type <> 'd') = 1))",
                zgh, nm, nm));
        p.put("zlJ", count(c, "SELECT count(DISTINCT c.lwbh) FROM " + SCHEMA + "t_kyxt_zlcyxx c " +
                "JOIN " + SCHEMA + "t_kyxt_zl z ON z.zlid = c.lwbh AND z.dke_op_type <> 'd' " +
                "WHERE c.dke_op_type <> 'd' AND c.zzzgh = ?", zgh));
        // 横向：负责人 fzrbh 是人员 GUID，经成员表 cyid→zgh 映射（同 mcp-wxut-main 口径），无映射才退姓名
        p.put("hxF", count(c, "SELECT count(*) FROM " + SCHEMA + "t_kyxt_hxxm h WHERE h.dke_op_type <> 'd' AND " +
                hxLeaderSql("h"), zgh, nm));
        p.put("hxJ", count(c, "SELECT count(DISTINCT r.htbh) FROM " + SCHEMA + "t_kyxt_hxxmry r " +
                "JOIN " + SCHEMA + "t_kyxt_hxxm h ON h.id = r.htbh AND h.dke_op_type <> 'd' " +
                "WHERE r.dke_op_type <> 'd' AND (r.zgh = ? OR (r.cymc = ? AND COALESCE(r.zgh,'') = '' " +
                "AND (SELECT count(*) FROM " + SCHEMA + "t_jzg j2 WHERE j2.xm = ? AND j2.dke_op_type <> 'd') = 1))",
                zgh, nm, nm));
        // 纵向
        p.put("zxJ", count(c, "SELECT count(*) FROM " + SCHEMA + "t_kyxt_zxxmry r WHERE r.zzgh = ? AND r.dke_op_type <> 'd' " +
                "AND EXISTS (SELECT 1 FROM " + SCHEMA + "t_kyxt_zxxm m WHERE m.xmbh = r.xmbh AND m.dke_op_type <> 'd')", zgh));
        // 经费到账（负责的横向项目，负责人口径同 hxF）
        p.put("jf", scalar(c, "SELECT COALESCE(SUM(d.dzje), 0) FROM " + SCHEMA + "t_kyxt_xmjf_dz d " +
                "WHERE d.dke_op_type <> 'd' AND d.xmbh IN " +
                "(SELECT h.id FROM " + SCHEMA + "t_kyxt_hxxm h WHERE h.dke_op_type <> 'd' AND " + hxLeaderSql("h") + ")",
                zgh, nm));
        // 教学评价（近三年）——CDC 快照须排除软删行（督导/评教均有墓碑行，不过滤会拉偏均分）
        p.put("pjS", avgScore(c, "SELECT zpf FROM " + SCHEMA + "t_zkxt_xspj WHERE jgh = ? AND dke_op_type <> 'd' AND xnxq >= to_char(now() - interval '3 year', 'YYYY')", zgh));
        // skrq 是 varchar（含 '-' 脏值），用字符串比较
        p.put("pjD", avgScore(c, "SELECT pjzf FROM " + SCHEMA + "t_zkxt_dd WHERE jgh = ? AND dke_op_type <> 'd' AND skrq >= to_char(now() - interval '3 year', 'YYYY-MM-DD')", zgh));
        p.put("pjT", avgScore(c, "SELECT pjzf FROM " + SCHEMA + "t_zkxt_tx WHERE jgh = ? AND dke_op_type <> 'd' AND skrq >= to_char(now() - interval '3 year', 'YYYY-MM-DD')", zgh));
        // 考核：年度列是 khnf（khnd 为 GUID，不可用作年份）
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT khnf, khjg FROM " + SCHEMA + "t_jzg_kh WHERE jsgh = ? AND dke_op_type <> 'd' " +
                "AND khnf IS NOT NULL ORDER BY khnf DESC LIMIT 20")) {
            ps.setString(1, zgh);
            ResultSet rs = ps.executeQuery();
            Map<String, String> kh = new LinkedHashMap<>();
            while (rs.next()) {
                String y = s(rs, "khnf");
                if (y.length() >= 4 && !kh.containsKey(y.substring(0, 4))) {
                    kh.put(y.substring(0, 4), khjgLabel(s(rs, "khjg")));
                }
            }
            p.put("kh2025", kh.getOrDefault("2025", ""));
            p.put("kh2024", kh.getOrDefault("2024", ""));
            p.put("kh2023", kh.getOrDefault("2023", ""));
        }
        p.put("cur", "");
        p.put("jg", "");
        return p;
    }

    private long count(Connection c, String sql, Object... args) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getLong(1) : 0;
        }
    }

    private String scalar(Connection c, String sql, Object... args) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ResultSet rs = ps.executeQuery();
            return rs.next() && rs.getObject(1) != null ? String.valueOf(rs.getBigDecimal(1).stripTrailingZeros().toPlainString()) : "0";
        }
    }

    /** 评分列多为 varchar 且可能脏：正则过滤后求均值 */
    private String avgScore(Connection c, String sql, Object... args) throws Exception {
        List<Double> vals = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                String v = rs.getString(1);
                if (v != null && v.trim().matches("^[0-9]+(\\.[0-9]+)?$")) {
                    double d = Double.parseDouble(v.trim());
                    // 0 分为未评/占位脏值（督导表 913 条 0.00），不计入均分
                    if (d > 0 && d <= 100) vals.add(d);
                }
            }
        }
        if (vals.isEmpty()) return "";
        double avg = vals.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        return String.format("%.1f", avg);
    }

    /** 手机号优先取 sjhm（lxdh 字段实测混有 QQ 号/固话，仅在没有手机号且格式像手机时兜底） */
    private static String pickPhone(String sjhm, String lxdh) {
        String m = sjhm == null ? "" : sjhm.trim();
        if (m.matches("^1[3-9]\\d{9}$")) return m;
        String l = lxdh == null ? "" : lxdh.trim();
        if (l.matches("^1[3-9]\\d{9}$")) return l;
        if (m.matches("^[0-9+\\-]{7,20}$")) return m;
        return "";
    }

    private static String zcLabel(String code) {
        if (code == null || code.isEmpty()) return "未填报";
        return ZC_INFER.getOrDefault(code, "代码" + code);
    }

    private static String xwLabel(String code) {
        if (code == null || code.isEmpty()) return "";
        String c = code.trim();
        if ("0".equals(c)) return "无";
        if (XW_INFER.containsKey(c)) return XW_INFER.get(c);
        if (c.length() == 3 && Character.isDigit(c.charAt(0))) {
            if (c.charAt(0) == '2') return "博士";
            if (c.charAt(0) == '3') return "硕士";
            if (c.charAt(0) == '4') return "学士";
        }
        return "代码" + c;
    }

    private static String mzLabel(String code) {
        if (code == null || code.isEmpty()) return "";
        String c = code.trim();
        if (c.length() == 2 && Character.isDigit(c.charAt(0)) && Character.isDigit(c.charAt(1))) {
            int i = Integer.parseInt(c);
            if (i >= 1 && i < MZ_NAMES.length) return MZ_NAMES[i];
        }
        return "代码" + c;
    }

    /** 横向项目负责人条件：fzrbh→成员表(cyid→zgh) 映射命中本人工号；无映射者退姓名（占位符顺序：工号, 姓名） */
    private static String hxLeaderSql(String alias) {
        String lm = "(SELECT cyid, max(zgh) zgh FROM " + SCHEMA + "t_kyxt_hxxmry " +
                "WHERE dke_op_type <> 'd' AND zgh IS NOT NULL AND cyid IS NOT NULL GROUP BY cyid) lm";
        return "(" + alias + ".fzrbh IN (SELECT cyid FROM " + lm + " WHERE lm.zgh = ?) " +
                "OR (" + alias + ".fzrxm = ? AND " + alias + ".fzrbh NOT IN (SELECT cyid FROM " + lm + ")))";
    }

    private static String khjgLabel(String code) {
        if (code == null || code.isEmpty()) return "未填";
        return KHJG_INFER.getOrDefault(code, code);
    }

    private void markDegraded(Exception e) {
        degradedUntil = System.currentTimeMillis() + 60_000L;
        log.warn("智能填报：数仓不可达（60s 降级窗口），本次返回空档案由用户手动补充。原因：{}", e.getMessage());
    }
}


