package com.wxut.agentplaza.service.form;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智能填报-规范字段目录。
 * 所有预置模板由本目录组装；自定义模板经 LLM 映射到本目录的 key 上。
 * 字段口径与 mcp-wxut-main 教师线工具（usr_gxai 数仓）保持一致。
 */
public final class FormFieldCatalog {

    private FormFieldCatalog() {}

    /** 字段定义：g=分组 label=展示名 src=db/ai/need key=数仓取值键；可选 input/options/editable/req/wide/role 供前台配置驱动渲染 */
    public static class Def {
        public final String g, label, src, key, basis, hint;
        public final double conf;
        public final String input, role;
        public final List<String> options;
        public final boolean editable, req, wide;
        public Def(String g, String label, String src, String key, double conf, String basis, String hint) {
            this(g, label, src, key, conf, basis, hint, "", null, false, false, false, "");
        }
        public Def(String g, String label, String src, String key, double conf, String basis, String hint,
                   String input, List<String> options, boolean editable, boolean req, boolean wide, String role) {
            this.g = g; this.label = label; this.src = src; this.key = key;
            this.conf = conf; this.basis = basis; this.hint = hint;
            this.input = input == null ? "" : input;
            this.options = options;
            this.editable = editable; this.req = req; this.wide = wide;
            this.role = role == null ? "" : role;
        }
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("g", g); m.put("label", label); m.put("src", src); m.put("key", key);
            m.put("conf", conf); m.put("basis", basis); m.put("hint", hint == null ? "" : hint);
            if (!input.isEmpty()) m.put("input", input);
            if (options != null && !options.isEmpty()) m.put("options", options);
            if (editable) m.put("editable", true);
            if (req) m.put("req", true);
            if (wide) m.put("wide", true);
            if (!role.isEmpty()) m.put("role", role);
            return m;
        }
    }

    private static final String JZG = "教职工主表（数仓）· 工号精确匹配";
    private static final String XL = "学历学位表（数仓）· 取最高学历记录";
    private static final String LW = "科研系统 · 论文表（数仓）· 第一作者工号口径";
    private static final String ZL = "科研系统 · 专利表（数仓）· 第一发明人 + 成员双口径";
    private static final String HX = "科研系统 · 横向项目表（数仓）· 负责人姓名 + 成员表";
    private static final String ZX = "科研系统 · 纵向项目表（数仓）· 参与人员工号";
    private static final String JF = "科研系统 · 经费到账表（数仓）· 按项目关联汇总";
    private static final String PJ = "教学评价表（数仓）· 近三年平均";
    private static final String KH = "年度考核表（数仓）· 按年度取最近记录";
    private static final String MZ = "教职工主表（数仓）· 民族代码（GB/T 3304）";
    private static final String ZZ = "教职工主表（数仓）· 政治面貌代码（GB/T 4762）";
    private static final String HY = "教职工主表（数仓）· 婚姻状况代码（GB/T 2261.2）";
    private static final String JK = "教职工主表（数仓）· 健康状况代码";

    private static Def F(String g, String label, String src, String key, double conf, String basis, String hint) {
        return new Def(g, label, src, key, conf, basis, hint);
    }

    private static final List<Def> G1 = Arrays.asList(
            F("g1", "姓名", "db", "name", .99, JZG, null),
            F("g1", "工号", "db", "zgh", .99, JZG, null),
            F("g1", "性别", "db", "gender", .99, JZG, null),
            F("g1", "出生年月", "db", "birth", .95, JZG, null),
            F("g1", "民族", "db", "mz", .62, MZ, null),
            F("g1", "籍贯", "need", "", 0, null, "数仓仅有行政区划代码且不全，请手动填写"),
            F("g1", "政治面貌", "db", "zz", .95, ZZ, null),
            F("g1", "现任职称", "db", "zc", .9, JZG, null),
            F("g1", "所在学院", "db", "college", .9, "教职工主表（数仓）· 部门归属", null),
            F("g1", "联系电话", "db", "phone", .95, JZG, null),
            F("g1", "电子邮箱", "db", "email", .95, JZG, null),
            F("g1", "参加工作时间", "db", "since", .95, JZG, null),
            F("g1", "现任职务", "need", "", 0, null, "数仓仅收录党政管理干部职务，未收录请手动填写"));

    private static final List<Def> G2 = Arrays.asList(
            F("g2", "最高学历", "db", "xl", .96, XL, null),
            F("g2", "最高学位", "db", "xw", .96, XL, null),
            F("g2", "毕业院校", "db", "xx", .93, XL, null),
            F("g2", "所学专业", "db", "zy", .93, XL, null),
            F("g2", "学位授予时间", "db", "xwTime", .9, XL, null));

    private static final List<Def> G3 = Arrays.asList(
            F("g3", "论文数（第一作者）", "db", "lwF", .98, LW, null),
            F("g3", "论文数（合计）", "db", "lwA", .85, LW, null),
            F("g3", "专利数（第一发明人）", "db", "zlF", .8, ZL, null),
            F("g3", "专利数（参与）", "db", "zlJ", .6, ZL, null),
            F("g3", "横向项目（负责）", "db", "hxF", .82, HX, null),
            F("g3", "横向项目（参与）", "db", "hxJ", .62, HX, null),
            F("g3", "纵向项目（参与）", "db", "zxJ", .85, ZX, null),
            F("g3", "科研经费到账（万元）", "db", "jf", .9, JF, null),
            F("g3", "代表作论文 一", "ai", "lws1", .9, "大模型基于论文表（数仓）检索结果整理 · 可重新生成或修改", null),
            F("g3", "代表作论文 二", "ai", "lws2", .9, "大模型基于论文表（数仓）检索结果整理", null),
            F("g3", "代表作论文 三", "ai", "lws3", .88, "大模型基于论文表（数仓）检索结果整理", null),
            F("g3", "科研业绩综述", "ai", "res1", .87, "大模型综合论文 / 专利 / 项目 / 经费数据起草", null));

    private static final List<Def> G4 = Arrays.asList(
            F("g4", "近三年学生评教均分", "db", "pjS", .96, PJ, null),
            F("g4", "近三年督导评价均分", "db", "pjD", .96, PJ, null),
            F("g4", "近三年同行评价均分", "db", "pjT", .96, PJ, null),
            F("g4", "年均教学工作量（学时）", "need", "", 0, null, "课表系统数据接入中，请手动填写"),
            F("g4", "主持教改项目数", "need", "", 0, null, "教研系统未接入数仓，请手动填写"),
            F("g4", "教学效果综述", "ai", "res2", .88, "大模型基于三类评价数据起草", null));

    private static final List<Def> G5 = Arrays.asList(
            F("g5", "年度考核（2025）", "db", "kh2025", .9, KH, null),
            F("g5", "年度考核（2024）", "db", "kh2024", .9, KH, null),
            F("g5", "年度考核（2023）", "db", "kh2023", .9, KH, null),
            F("g5", "荣誉称号", "need", "", 0, null, "数仓未采集，请手动填写获奖名称与年度"));

    private static final List<Def> G6 = Arrays.asList(
            F("g6", "个人述职概要", "ai", "narr1", .86, "大模型基于数仓事实起草 · 请核对后修改", null),
            F("g6", "申报理由与未来规划", "ai", "narr2", .84, "大模型基于数仓事实起草 · 请核对后修改", null));

    /** 考核表实模板专用组：基本信息（与省级登记表单元格一一对应） */
    private static final List<Def> KH_BASE = Arrays.asList(
            F("g1", "姓名", "db", "name", .99, JZG, null),
            F("g1", "性别", "db", "gender", .99, JZG, null),
            F("g1", "出生年月", "db", "birth", .95, JZG, null),
            F("g1", "民族", "db", "mz", .62, MZ, null),
            F("g1", "政治面貌", "db", "zz", .95, ZZ, null),
            F("g1", "文化程度", "db", "xl", .96, XL, null),
            F("g1", "岗位类别", "need", "", 0, null, "通常为“专业技术”，请手动确认"),
            F("g1", "岗位等级", "need", "", 0, null, "数仓未采集，请手动填写"),
            F("g1", "岗位名称", "db", "zc", .9, JZG, null));

    /** 考核表实模板专用组：德能勤绩廉素材（material=用户输入，供 AI 起草本人总结） */
    private static final List<Def> KH_MATERIAL = Arrays.asList(
            F("gm", "绩 · 本年度工作要点", "material", "matJi", 0, null, "必填。每行一条，AI 将逐条写入总结并归类到教学/科研/竞赛/建设等条目"),
            F("gm", "德 · 思想政治与师德师风", "material", "matDe", 0, null, "选填。理论学习、师德建设等要点"),
            F("gm", "能 · 业务能力提升", "material", "matNeng", 0, null, "选填。培训取证、企业实践等要点"),
            F("gm", "勤 · 工作态度与出勤", "material", "matQin", 0, null, "选填。出勤、社会兼职等要点"),
            F("gm", "廉 · 廉洁自律", "material", "matLian", 0, null, "选填。纪律学习、廉洁承诺等要点"),
            F("gm", "其他补充素材", "material", "matQt", 0, null, "选填。意识形态研判、培训学时等"));

    /** 考核表实模板专用组：本人总结（AI 长文本，写入“本 人 总 结”大格） */
    private static final List<Def> KH_SUMMARY = Arrays.asList(
            F("g6", "本 人 总 结", "ai", "summary1", .86,
                    "AI 结合数仓事实与您的素材，按“德、能、勤、绩、廉”框架起草（篇幅随事实多少自然伸缩，因人而异）· 请逐句核对", null));

    private static final String HX_DEV_OPT_1 = "使用学校重大设备或教学资源（指使用单台价值二十万元及以上的设备、设施）";
    private static final String HX_DEV_OPT_2 = "使用学校普通实验实训设备或教学资源";
    private static final String HX_DEV_OPT_3 = "其他";

    /** 横向项目立项申请表专用组 hx1：项目与负责人信息（数仓带出负责人 / 联系方式 / 所在部门，可修改） */
    private static final List<Def> HXGL_INFO = Arrays.asList(
            new Def("hx1", "项目名称", "need", "", 0, null, "必填。填写横向项目合同名称", "", null, false, true, false, ""),
            new Def("hx1", "合作单位", "need", "", 0, null, "必填。填写合作企业 / 单位全称", "", null, false, true, false, ""),
            new Def("hx1", "合同金额（万元）", "need", "", 0, null, "必填。填写合同金额（万元）", "number", null, false, true, false, ""),
            new Def("hx1", "项目负责人", "db", "name", .99, JZG, "数仓自动带出，可修改", "", null, true, false, false, ""),
            new Def("hx1", "联系方式", "db", "phone", .95, JZG, "数仓自动带出，可修改", "", null, true, false, false, ""),
            new Def("hx1", "所在部门", "db", "college", .9, "教职工主表（数仓）· 部门归属", "数仓自动带出，可修改", "", null, true, false, false, ""),
            new Def("hx1", "合同类别", "need", "", 0, null, "必选。单选", "select",
                    Arrays.asList("技术开发", "技术服务", "技术咨询", "技术转让", "技术许可"), false, true, false, ""),
            new Def("hx1", "项目起止时间", "need", "", 0, null, "必填。选择项目开始与结束日期", "daterange", null, false, true, false, ""),
            new Def("hx1", "设备资源使用情况", "need", "", 0, null, "必选。单选", "radio",
                    Arrays.asList(HX_DEV_OPT_1, HX_DEV_OPT_2, HX_DEV_OPT_3), false, true, false, "")
    );

    /** 横向项目立项申请表专用组 hx2：承诺与审批（线下签署，系统不生成、不代填） */
    private static final List<Def> HXGL_REVIEW = Arrays.asList(
            new Def("hx2", "项目负责人承诺（签字）", "need", "", 0, null, "本人承诺与签字区，线下签署，系统不代填", "", null, false, false, true, "review"),
            new Def("hx2", "所在部门意见", "need", "", 0, null, "由所在部门负责人填写并签章，系统不生成、不代填", "", null, false, false, true, "review"),
            new Def("hx2", "科技产业处意见", "need", "", 0, null, "由科技产业处负责人填写并签章，系统不生成、不代填", "", null, false, false, true, "review"),
            new Def("hx2", "分管校领导审批（50万元以上）", "need", "", 0, null, "50万元以上项目由分管校领导审批签字，系统不生成、不代填", "", null, false, false, true, "review"),
            new Def("hx2", "校长审批（100万元以上）", "need", "", 0, null, "100万元以上项目由校长审批签字，系统不生成、不代填", "", null, false, false, true, "review")
    );

    /** 全量目录（职称评审业绩表 = 41 项） */
    public static List<Def> full() {
        List<Def> all = new ArrayList<>();
        all.addAll(G1); all.addAll(G2); all.addAll(G3); all.addAll(G4); all.addAll(G5); all.addAll(G6);
        return all;
    }

    /** 年度考核登记表（省级实模板版）字段：9 基本信息 + 6 素材 + 1 本人总结 = 16 项 */
    public static List<Map<String, Object>> khglFields() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (List<Def> g : Arrays.asList(KH_BASE, KH_MATERIAL, KH_SUMMARY)) {
            for (Def d : g) out.add(d.toMap());
        }
        return out;
    }

    private static List<Map<String, Object>> defs(List<Def>... groups) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (List<Def> g : groups) for (Def d : g) out.add(d.toMap());
        return out;
    }

    private static List<Map<String, Object>> defsExtra(List<Def> group, String g, Object[][] extra) {
        List<Map<String, Object>> out = defs(group);
        for (Object[] e : extra) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("g", g); m.put("label", (String) e[0]);
            if (e.length >= 6) { // {label, src, key, conf, basis, hint}
                m.put("src", e[1]); m.put("key", e[2]); m.put("conf", e[3]);
                m.put("basis", e[4]); m.put("hint", e[5] == null ? "" : e[5]);
            } else {
                m.put("src", "need"); m.put("key", "");
                m.put("conf", 0.0); m.put("basis", ""); m.put("hint", (String) e[1]);
            }
            out.add(m);
        }
        return out;
    }

    /** 横向项目立项申请表字段：9 项目/负责人信息（含数仓直填 3 项）+ 5 承诺/审批（线下签署） */
    public static List<Map<String, Object>> hxxmlxFields() {
        return defs(HXGL_INFO, HXGL_REVIEW);
    }

    /** 预置模板定义：两套实模板（均可导出 Word）；不再内置无文件的占位模板 */
    public static List<Object[]> presets() {
        List<Object[]> out = new ArrayList<>();
        out.add(new Object[]{"年度考核登记表", "江苏省事业单位工作人员年度考核 · 实模板可导出 Word",
                "基本信息数仓带出，本人总结结合数仓事实与本人素材 AI 起草、因人而异，导出原版式 Word，意见区留白线下签署。",
                khglFields(), "docx", "khgl-blank.docx", "classpath:form-templates/khgl-blank.docx"});
        out.add(new Object[]{"横向项目立项申请表", "横向科研项目立项 · 实模板可导出 Word",
                "数仓自动带出项目负责人 / 联系方式 / 所在部门，填写项目与合作信息、选择合同类别与设备资源，导出原版式 Word，承诺与审批意见区留白线下签署。",
                hxxmlxFields(), "docx", "hxxmlx-blank.docx", "classpath:form-templates/hxxmlx-blank.docx"});
        return out;
    }

    @SafeVarargs
    private static List<Def> concat(List<Def>... lists) {
        List<Def> out = new ArrayList<>();
        for (List<Def> l : lists) out.addAll(l);
        return out;
    }

    public static final Map<String, String> GROUPS = new LinkedHashMap<>();

    static {
        GROUPS.put("g1", "基本信息"); GROUPS.put("g2", "学历学位"); GROUPS.put("g3", "科研业绩");
        GROUPS.put("g4", "教学评价"); GROUPS.put("g5", "考核与荣誉"); GROUPS.put("g6", "个人陈述");
        GROUPS.put("gm", "总结素材");
        GROUPS.put("hx1", "项目与负责人信息"); GROUPS.put("hx2", "承诺与审批");
    }

    /** 自定义模板常见同义标签 → 规范字段 key（仅精确匹配，避免"所在学院意见"误命中"所在学院"） */
    private static final Map<String, String> LABEL_ALIAS = new LinkedHashMap<>();
    static {
        LABEL_ALIAS.put("姓名", "name");
        LABEL_ALIAS.put("工号", "zgh");
        LABEL_ALIAS.put("职工号", "zgh");
        LABEL_ALIAS.put("性别", "gender");
        LABEL_ALIAS.put("出生年月", "birth");
        LABEL_ALIAS.put("出生日期", "birth");
        LABEL_ALIAS.put("民族", "mz");
        LABEL_ALIAS.put("政治面貌", "zz");
        LABEL_ALIAS.put("现任职称", "zc");
        LABEL_ALIAS.put("职称", "zc");
        LABEL_ALIAS.put("专业技术职务", "zc");
        LABEL_ALIAS.put("所在学院", "college");
        LABEL_ALIAS.put("所属学院", "college");
        LABEL_ALIAS.put("学院", "college");
        LABEL_ALIAS.put("所在部门", "college");
        LABEL_ALIAS.put("部门", "college");
        LABEL_ALIAS.put("所在单位", "college");
        LABEL_ALIAS.put("联系电话", "phone");
        LABEL_ALIAS.put("手机号", "phone");
        LABEL_ALIAS.put("手机号码", "phone");
        LABEL_ALIAS.put("手机", "phone");
        LABEL_ALIAS.put("电话", "phone");
        LABEL_ALIAS.put("联系方式", "phone");
        LABEL_ALIAS.put("移动电话", "phone");
        LABEL_ALIAS.put("电子邮箱", "email");
        LABEL_ALIAS.put("邮箱", "email");
        LABEL_ALIAS.put("电子邮件", "email");
        LABEL_ALIAS.put("E-mail", "email");
        LABEL_ALIAS.put("email", "email");
        LABEL_ALIAS.put("参加工作时间", "since");
        LABEL_ALIAS.put("入职时间", "since");
    }

    /** 按标签精确匹配规范字段定义（别名归一化；未命中返回 null） */
    public static Def resolveByAlias(String label) {
        if (label == null) return null;
        String t = label.replaceAll("\\s+", "").replaceFirst("^[一二三四五六七八九十]+[、.．]", "")
                .replaceAll("[（(][^（）()]*[）)]$", "").trim();
        String key = LABEL_ALIAS.get(t);
        if (key == null) return null;
        return defByKey(key);
    }

    /** 按规范 key 取字段定义（首个命中） */
    public static Def defByKey(String key) {
        if (key == null || key.isEmpty()) return null;
        for (Def d : full()) {
            if (key.equals(d.key)) return d;
        }
        return null;
    }

    /** 是否有"规范 key 映射"的别名标签（供字段映射启发式使用） */
    public static boolean isAliasLabel(String label) {
        return resolveByAlias(label) != null;
    }

    /** 意见 / 审核 / 签章类栏位：由相关单位或负责人填写，不参与 AI 起草 */
    public static boolean isReviewLabel(String label) {
        if (label == null) return false;
        String t = label.replaceAll("\\s+", "");
        return t.matches(".*(意见|审核|审批|评语|鉴定|签字|签名|盖章|评价).*");
    }

    /** 自定义模板中适合 AI 起草 / 润色的叙述性栏位（根据 OCR 识别出的标签语义判断，不写死模板字段） */
    public static boolean isAiDraftableLabel(String label) {
        if (label == null) return false;
        String t = label.replaceAll("\\s+", "").replaceFirst("^[一二三四五六七八九十]+[、.．]", "")
                .replaceAll("[（(][^（）()]*[）)]$", "").trim();
        if (t.isEmpty() || resolveByAlias(t) != null) return false;
        if (isReviewLabel(t)) return false;
        // 单位名称 / 联系人 / 时间 / 数量等事实型栏位不交给 AI 编造
        if (t.matches(".*(单位名称|企业名称|公司名称|联系人|电话|手机|邮箱|日期|时间|天数|学时|编号|身份证|金额|经费|姓名|工号|岗位|职务)(（.*）)?$")) return false;
        return t.matches(".*(内容|目标|成果|计划|规划|总结|述职|理由|说明|简介|综述|概述|建议|思路|举措|措施|设想).*");
    }

    /** 自定义模板 AI 栏位的生成要求（按栏目语义给出，而非套用考核表/申报书口吻） */
    public static String customNarrativeBrief(String label) {
        String t = label == null ? "" : label.replaceAll("\\s+", "");
        if (t.matches(".*(实践内容|工作内容|实践任务|内容与目标|实践目标).*")) {
            return "围绕该教师参加实践（如企业实践、挂职锻炼等）的实践内容与目标撰写正文，150-250字："
                    + "结合其所在学院、职称等真实信息，写清实践岗位职责、拟解决的实际问题、技术应用与教学转化目标；"
                    + "表单已填写的企业、岗位、时间等信息必须与之保持一致；禁止编造具体项目名、荣誉或数字，不要写空泛套话。";
        }
        if (t.matches(".*(预期成果|预期目标|预期成效|成果).*")) {
            return "围绕该教师本次实践的预期成果撰写正文，120-200字："
                    + "从专业建设、课程与教学、技术技能提升、校企合作等角度结合其岗位与学院实际展开；"
                    + "禁止编造具体奖项、论文、项目名称或数字，表述具体可检验，不要写空泛套话。";
        }
        if (t.matches(".*(总结|述职).*")) {
            return "围绕该栏目撰写个人总结/述职正文，150-250字：内容必须贴合该教师本人岗位与表单已填写信息，有事实的部分具体写、无事实的部分简略带过；禁止编造数字、荣誉或经历。";
        }
        if (t.matches(".*(理由|申请原因).*")) {
            return "围绕该栏目撰写申请/申报理由，120-200字：结合该教师岗位、专业方向与表单已填写内容，说明必要性、匹配度与可行性；禁止编造具体事实。";
        }
        if (t.matches(".*(计划|规划|设想|思路|举措|措施).*")) {
            return "围绕该栏目撰写计划/规划类正文，120-200字：结合该教师岗位与表单已填写信息，分阶段或分方面给出可落地的安排；禁止编造具体项目名、荣誉或数字。";
        }
        return "围绕栏目「" + (label == null ? "" : label.trim()) + "」撰写正文，120-200字：仅依据给定事实数据与表单已填写栏位，贴合该教师岗位实际，表述具体；禁止编造具体单位名称、项目名、荣誉或数字，不要写与栏目无关的套话。";
    }

    /** 叙述字段的生成说明（key → 生成要求），供 LLM 与兜底文案使用 */
    public static String narrativeBrief(String key) {
        switch (key == null ? "" : key) {
            case "summary1": return "事业单位年度考核登记表的“本 人 总 结”。核心原则：内容必须全部来自该教师本人的事实数据与素材，不同教师的总结必须明显不同。"
                    + "篇幅随素材与事实的多少自然伸缩（通常 600–1400 字），严禁为凑字数写空话。"
                    + "开头不要用固定政治表态句式（如“始终坚持以……为指导”“认真贯彻党的教育方针”这类通用开场），直接从本人岗位与年度主要工作事实切入，一到两句。"
                    + "然后按“德：”“能：”“勤：”“绩：”“廉：”“其他：”分段：绩最详尽——先一句个人成果（用事实数据中的论文/专利/项目/经费等具体数字），再按素材逐条以（1）（2）（3）（4）分条展开；"
                    + "德/能/勤/廉/其他**只有在教师提供了对应素材时才展开写**（用素材中有信息量的原话改写），未提供素材的维度**只写一句话**带过，绝不逐条罗列通用政治套话或与本人无关的表述。"
                    + "结尾用两三句写不足与下一年展望（同样贴合本人实际，不空泛）。禁止编造任何数字、荣誉、项目名；禁止整段照搬通用模板语句。";
            case "narr1": return "个人述职概要，150-250字，涵盖教学、科研、管理工作，只使用给定事实数据";
            case "narr2": return "申报理由与未来三年规划，120-200字，围绕业绩证据链展开";
            case "res1": return "科研业绩综述，100-180字，突出结构均衡性与经费规模";
            case "res2": return "教学效果综述，100-180字，围绕三类评价一致性与工作量";
            case "lws1": case "lws2": case "lws3": return "将论文题名、期刊、年份整理为一条规范引用格式";
            default: return "依据给定事实数据撰写该栏目内容，120-200字";
        }
    }
}
