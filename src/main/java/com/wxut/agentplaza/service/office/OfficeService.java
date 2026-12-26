package com.wxut.agentplaza.service.office;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.entity.FormTemplate;
import com.wxut.agentplaza.entity.Kb;
import com.wxut.agentplaza.entity.OfficeGuide;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.exception.ContextExceededException;
import com.wxut.agentplaza.mapper.FormTemplateMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.OfficeGuideMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.form.FormLlmService;
import com.wxut.agentplaza.service.kb.KbSearchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 办事流：按事项检索学校制度知识库 → 大模型整理「办理条件 / 材料清单 / 办理步骤 / 注意事项 + 制度依据」
 * → 持久化指引记录 → 一键带入对应智能填报表单（沿用表单记忆预填）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OfficeService {

    private final OfficeGuideMapper guideMapper;
    private final FormTemplateMapper templateMapper;
    private final KbMapper kbMapper;
    private final KbSearchService searchService;
    private final FormLlmService llm;
    private final PermissionService permissionService;
    private final SysUserMapper userMapper;
    private final TeacherContextService teacherContext;
    private final ObjectMapper om = new ObjectMapper();

    /** 事项目录（MVP 四个高频事项，模板按名称运行时匹配，不写死模板 id） */
    public static class Scenario {
        public final String key, title, desc, icon, templateName;
        public final List<String> questions;
        Scenario(String key, String title, String desc, String icon, String templateName, String... questions) {
            this.key = key; this.title = title; this.desc = desc; this.icon = icon;
            this.templateName = templateName;
            this.questions = Arrays.asList(questions);
        }
    }

    private static final List<Scenario> SCENARIOS = Arrays.asList(
            new Scenario("title_review", "职称评审材料准备",
                    "核对申报条件、业绩成果材料与评审流程，理清需要准备哪些证明，再进入职称评审业绩表逐项填报。",
                    "cap", "职称评审业绩表",
                    "职称评审需要满足哪些申报条件？", "职称评审要准备哪些业绩材料？"),
            new Scenario("annual_review", "年度考核登记",
                    "确认年度考核表的填写口径、考核流程与提交要求，直接衔接年度考核登记表填报与导出。",
                    "clipboard", "年度考核登记表",
                    "年度考核登记表怎么填写？", "年度考核有哪些流程和要求？"),
            new Scenario("research_stats", "科研业绩统计",
                    "梳理论文、课题、专利等科研成果的统计口径与材料要求，直接带入科研业绩统计表。",
                    "flask", "科研业绩统计表",
                    "科研业绩统计包含哪些内容？", "科研成果材料如何认定？"),
            new Scenario("info_collect", "教师基本信息采集",
                    "明确教师基本信息采集的范围、字段口径与核对要求，衔接教师基本信息采集表。",
                    "users", "教师基本信息采集表",
                    "教师基本信息采集需要核对哪些内容？", "基本信息采集表怎么填？")
    );

    /** 校园业务系统入口白名单（与融合门户一致，后端统一下发，前端只展示这里给出的入口）。 key -> {名称, 地址, 说明} */
    private static final Map<String, String[]> SYSTEM_DIR = new LinkedHashMap<>();
    static {
        SYSTEM_DIR.put("rsxt", new String[]{"人事系统", "http://210.28.145.44/base/frame/sso.jsp?", "教职工请假考勤、岗位聘用、基本信息采集"});
        SYSTEM_DIR.put("zcps", new String[]{"职称评审系统", "https://rsxt.wxut.edu.cn/hr/base/frame/login_new.jsp?FM_SYS_ID=wxzy_rs", "职称申报与评审材料提交"});
        SYSTEM_DIR.put("xtbg", new String[]{"协同办公", "https://xtbg.wxut.edu.cn/", "公文流转、请示报告与线上审批"});
        SYSTEM_DIR.put("eip", new String[]{"一站式服务大厅", "http://eip.wxut.edu.cn/EIP/user/index.htm", "各类线上办事申请与流程查询"});
        SYSTEM_DIR.put("jw", new String[]{"智慧教务", "https://zhjw.wxut.edu.cn/sso.jsp", "课表、调停课、成绩录入、学籍等教务事项"});
        SYSTEM_DIR.put("jkfl", new String[]{"教考分离平台", "https://jkfl.wxut.edu.cn/admin/index.php?act=caslogin&mark=WXUT", "命题、组卷、考试与考务安排"});
        SYSTEM_DIR.put("zhzj", new String[]{"智慧职教", "https://zjy2.icve.com.cn/prod-api/authManager/caslogin/validateLogin?code=wxzyjsxy", "在线课程建设与教学资源上传"});
        SYSTEM_DIR.put("ky", new String[]{"科研系统", "https://ky.wxut.edu.cn/userAction!do_casLogin.action", "科研项目申报、论文成果登记与科研统计"});
        SYSTEM_DIR.put("cw", new String[]{"财务系统", "http://210.28.144.51/WFManager/homesso.jsp", "报销、借款、经费与预算业务"});
        SYSTEM_DIR.put("xmjx", new String[]{"预算绩效内控一体化系统", "http://xmjx.wxut.edu.cn", "预算编制、绩效管理与内控"});
        SYSTEM_DIR.put("cght", new String[]{"采购及合同", "https://cght.wxut.edu.cn/sso/caslogin.jsp", "采购申请、合同审批与验收"});
        SYSTEM_DIR.put("zcgl", new String[]{"资产管理系统", "https://zcgl.jsed.edu.cn/sso/wxut", "固定资产登记、调拨与报废处置"});
        SYSTEM_DIR.put("gyf", new String[]{"公用房管理系统", "http://gyf.wxut.edu.cn", "公用房配置与使用管理"});
        SYSTEM_DIR.put("xg", new String[]{"学工系统", "http://xg.wxut.edu.cn/", "学生请假、评奖评优、资助与违纪处理"});
        SYSTEM_DIR.put("ssgl", new String[]{"智慧宿管", "https://innvotepc.wxut.edu.cn/", "住宿、查寝、退宿等宿舍事务"});
        SYSTEM_DIR.put("tsg", new String[]{"图书馆系统", "https://lsp-s.chaoxing.com/casBase/wxit/init?refer=https%3A%2F%2Fopac.wxut.edu.cn%3A8092%2Ffind%2Fsso%2Flogin%2Fwxut%2F0%3FpageType%3D0%26navigation%3D1", "图书借阅、文献检索与查新"});
        SYSTEM_DIR.put("sjdn", new String[]{"数据大脑", "https://rhmh.wxut.edu.cn/#/other/report-export", "数据报表与统计查询"});
        SYSTEM_DIR.put("sc", new String[]{"大学生双创系统", "http://210.28.144.187/", "创新创业项目与学科竞赛"});
        SYSTEM_DIR.put("xl", new String[]{"心理系统管理端", "http://xlxt.wxut.edu.cn/admin/web/sso", "学生心理测评与危机干预"});
        SYSTEM_DIR.put("car", new String[]{"校园交通综合管理系统", "http://car.wxut.edu.cn", "车辆通行证与校园交通管理"});
        SYSTEM_DIR.put("da", new String[]{"档案管理系统", "http://210.28.145.47:9090/cas/index.do", "档案归档与查档"});
        SYSTEM_DIR.put("jxjx", new String[]{"继续教育平台", "https://px.wxut.edu.cn/admin", "培训进修与继续教育学时"});
        SYSTEM_DIR.put("rw", new String[]{"人武系统", "http://rwxt.wxut.edu.cn/", "征兵、军训与国防教育"});
        SYSTEM_DIR.put("pu", new String[]{"PU平台", "http://www.pocketuni.net/", "第二课堂、社团与校园活动"});
    }

    /** 办事意图关键词 -> 系统 key（按顺序匹配、去重后最多返回 4 个）。系统入口未对接业务接口，仅作跳转。 */
    private static final Object[][] SYSTEM_RULES = new Object[][]{
            {new String[]{"学生请假", "学生考勤", "课堂考勤", "学生销假"}, new String[]{"xg", "xtbg"}},
            {new String[]{"请假", "销假", "考勤", "休假", "病假", "事假", "婚假", "产假", "陪产假", "育儿假", "探亲假", "丧假", "调休", "旷工"}, new String[]{"rsxt", "xtbg", "eip"}},
            {new String[]{"职称", "评审", "聘任"}, new String[]{"zcps", "rsxt"}},
            {new String[]{"年度考核", "考核登记", "师德考核", "聘期考核"}, new String[]{"rsxt", "xtbg"}},
            {new String[]{"调课", "停课", "代课", "补课", "课表", "排课", "成绩", "缓考", "补考", "选课", "学籍", "毕业设计", "教学任务", "培养方案", "实习"}, new String[]{"jw"}},
            {new String[]{"课程建设", "在线课程", "教学资源", "智慧职教"}, new String[]{"zhzj", "jw"}},
            {new String[]{"考试", "命题", "组卷", "考务", "监考", "阅卷"}, new String[]{"jkfl", "jw"}},
            {new String[]{"科研", "课题", "论文", "专利", "科研成果", "项目申报", "横向", "纵向", "成果转化"}, new String[]{"ky", "sjdn"}},
            {new String[]{"报销", "发票", "差旅", "借款", "经费", "财务", "劳务费"}, new String[]{"cw"}},
            {new String[]{"预算", "内控", "绩效"}, new String[]{"cw", "xmjx"}},
            {new String[]{"采购", "招标", "比选", "合同", "验收", "询价", "供应商"}, new String[]{"cght"}},
            {new String[]{"资产", "固定资产", "报废", "调拨", "设备"}, new String[]{"zcgl"}},
            {new String[]{"公用房", "办公用房", "周转房", "住房"}, new String[]{"gyf"}},
            {new String[]{"评奖评优", "奖学金", "助学金", "困难生", "困难认定", "助学贷款", "违纪", "处分", "辅导员", "迎新", "学生证", "学生信息", "班级", "学业预警", "帮扶"}, new String[]{"xg"}},
            {new String[]{"宿舍", "住宿", "查寝", "退宿", "宿管"}, new String[]{"ssgl", "xg"}},
            {new String[]{"心理", "咨询", "危机"}, new String[]{"xl"}},
            {new String[]{"档案", "查档", "归档"}, new String[]{"da"}},
            {new String[]{"车辆", "通行证", "停车", "校园交通"}, new String[]{"car"}},
            {new String[]{"培训", "进修", "继续教育", "学分", "学时"}, new String[]{"jxjx", "rsxt"}},
            {new String[]{"双创", "创新创业", "竞赛", "大创", "技能大赛"}, new String[]{"sc"}},
            {new String[]{"图书", "文献", "借阅", "查新", "数据库"}, new String[]{"tsg"}},
            {new String[]{"报表", "统计", "数据查询", "数据导出"}, new String[]{"sjdn"}},
            {new String[]{"征兵", "军训", "入伍", "国防", "户籍"}, new String[]{"rw"}},
            {new String[]{"工会", "社团", "第二课堂", "志愿服务", "校园活动"}, new String[]{"pu"}},
            {new String[]{"网络", "一卡通", "邮箱", "VPN", "信息系统", "账号"}, new String[]{"eip"}}
    };

    private static List<Map<String, Object>> systemsFor(String query, Scenario sc) {
        String q = query == null ? "" : query;
        String qu = q.toUpperCase();
        LinkedHashMap<String, String[]> picked = new LinkedHashMap<>();
        if (sc != null) {
            if ("title_review".equals(sc.key)) { picked.put("zcps", SYSTEM_DIR.get("zcps")); picked.put("rsxt", SYSTEM_DIR.get("rsxt")); }
            else if ("annual_review".equals(sc.key)) { picked.put("rsxt", SYSTEM_DIR.get("rsxt")); picked.put("xtbg", SYSTEM_DIR.get("xtbg")); }
            else if ("research_stats".equals(sc.key)) { picked.put("ky", SYSTEM_DIR.get("ky")); picked.put("sjdn", SYSTEM_DIR.get("sjdn")); }
            else if ("info_collect".equals(sc.key)) { picked.put("rsxt", SYSTEM_DIR.get("rsxt")); picked.put("eip", SYSTEM_DIR.get("eip")); }
        }
        for (Object[] rule : SYSTEM_RULES) {
            String[] kws = (String[]) rule[0];
            boolean hit = false;
            for (String kw : kws) {
                if (q.contains(kw) || qu.contains(kw.toUpperCase())) { hit = true; break; }
            }
            if (!hit) continue;
            for (String key : (String[]) rule[1]) {
                String[] info = SYSTEM_DIR.get(key);
                if (info != null && picked.size() < 4) picked.putIfAbsent(key, info);
            }
        }
        if (picked.isEmpty()) picked.put("eip", SYSTEM_DIR.get("eip"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, String[]> e : picked.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", e.getKey());
            m.put("name", e.getValue()[0]);
            m.put("url", e.getValue()[1]);
            m.put("note", e.getValue()[2]);
            out.add(m);
        }
        return out;
    }

    public List<Map<String, Object>> scenarios() {
        List<FormTemplate> templates = templateMapper.selectList(
                new LambdaQueryWrapper<FormTemplate>().eq(FormTemplate::getStatus, 1));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Scenario s : SCENARIOS) {
            FormTemplate tpl = matchTemplate(templates, s.templateName);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", s.key);
            m.put("title", s.title);
            m.put("desc", s.desc);
            m.put("icon", s.icon);
            m.put("questions", s.questions);
            m.put("templateId", tpl == null ? null : tpl.getId());
            m.put("templateName", tpl == null ? null : tpl.getName());
            m.put("templateReady", tpl != null);
            m.put("hasFile", tpl != null && tpl.getFilePath() != null && !tpl.getFilePath().isEmpty());
            out.add(m);
        }
        return out;
    }

    private FormTemplate matchTemplate(List<FormTemplate> templates, String name) {
        if (name == null) return null;
        FormTemplate fuzzy = null;
        for (FormTemplate t : templates) {
            if (t.getName() == null) continue;
            if (t.getName().equals(name)) return t;
            if (fuzzy == null && (t.getName().contains(name) || name.contains(t.getName()))) fuzzy = t;
        }
        return fuzzy;
    }

    private Scenario scenarioOf(String key) {
        if (key == null) return null;
        for (Scenario s : SCENARIOS) if (s.key.equals(key)) return s;
        return null;
    }

    public Map<String, Object> history(Long userId) {
        List<OfficeGuide> rows = guideMapper.selectList(new LambdaQueryWrapper<OfficeGuide>()
                .eq(OfficeGuide::getUserId, userId)
                .orderByDesc(OfficeGuide::getCreatedAt)
                .last("LIMIT 12"));
        List<Map<String, Object>> records = new ArrayList<>();
        for (OfficeGuide g : rows) records.add(summaryOf(g));
        long total = nz(guideMapper.selectCount(new LambdaQueryWrapper<OfficeGuide>().eq(OfficeGuide::getUserId, userId)));
        long started = nz(guideMapper.selectCount(new LambdaQueryWrapper<OfficeGuide>()
                .eq(OfficeGuide::getUserId, userId).eq(OfficeGuide::getStatus, "started")));
        long done = nz(guideMapper.selectCount(new LambdaQueryWrapper<OfficeGuide>()
                .eq(OfficeGuide::getUserId, userId).eq(OfficeGuide::getStatus, "done")));
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", total);
        stats.put("started", started);
        stats.put("done", done);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("stats", stats);
        return out;
    }

    private long nz(Long v) { return v == null ? 0L : v; }

    private Map<String, Object> summaryOf(OfficeGuide g) {
        Scenario s = scenarioOf(g.getScenarioKey());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", g.getId());
        m.put("scenarioKey", g.getScenarioKey());
        m.put("scenarioTitle", s != null ? s.title : "办事咨询");
        m.put("question", g.getQuestion());
        m.put("templateId", g.getTemplateId());
        m.put("templateName", g.getTemplateName());
        m.put("status", g.getStatus());
        m.put("feedback", g.getFeedback());
        m.put("feedbackReason", g.getFeedbackReason() == null ? "" : g.getFeedbackReason());
        m.put("feedbackNote", g.getFeedbackNote() == null ? "" : g.getFeedbackNote());
        m.put("feedbackAt", g.getFeedbackAt() == null ? "" : g.getFeedbackAt().toString().replace('T', ' '));
        m.put("feedbackHandled", g.getFeedbackHandled() == null ? 0 : g.getFeedbackHandled());
        m.put("createdAt", g.getCreatedAt() == null ? "" : g.getCreatedAt().toString().replace('T', ' '));
        return m;
    }

    public Map<String, Object> get(Long userId, Long id) {
        OfficeGuide g = requireOwned(userId, id);
        return detailOf(g);
    }

    private OfficeGuide requireOwned(Long userId, Long id) {
        OfficeGuide g = id == null ? null : guideMapper.selectById(id);
        if (g == null) throw new BusinessException(404, "办理指引不存在或已删除");
        if (userId == null || !userId.equals(g.getUserId())) throw new BusinessException(403, "仅可查看本人的办理指引");
        return g;
    }

    private Map<String, Object> detailOf(OfficeGuide g) {
        Map<String, Object> out = summaryOf(g);
        out.put("guide", parseJson(g.getGuideJson(), Map.class, new LinkedHashMap<String, Object>()));
        out.put("citations", parseJson(g.getCitationsJson(), List.class, new ArrayList<Object>()));
        out.put("systems", systemsFor(g.getQuestion(), scenarioOf(g.getScenarioKey())));
        out.put("updatedAt", g.getUpdatedAt() == null ? "" : g.getUpdatedAt().toString().replace('T', ' '));
        return out;
    }

    private <T> T parseJson(String json, Class<T> cls, T fallback) {
        if (json == null || json.trim().isEmpty()) return fallback;
        try { return om.readValue(json, cls); } catch (Exception e) { return fallback; }
    }

    public Map<String, Object> createGuide(Long userId, String scenarioKey, String question) {
        SysUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) throw new BusinessException(401, "请先登录后再使用");
        Scenario sc = scenarioOf(scenarioKey);
        String q = question == null ? "" : question.trim();
        if (q.length() > 500) q = q.substring(0, 500);
        if (q.isEmpty()) {
            if (sc == null) throw new BusinessException(400, "请先选择办理事项，或输入要咨询的具体问题");
            q = sc.title + "的办理条件、所需材料和办理步骤是什么？";
        }
        // 对话入口未显式选事项时，按问题关键词自动匹配办事事项（用于衔接智能填报模板与系统入口）
        if (sc == null) {
            if (q.contains("职称")) sc = scenarioOf("title_review");
            else if (q.contains("年度考核") || q.contains("考核登记")) sc = scenarioOf("annual_review");
            else if (q.contains("科研业绩") || q.contains("科研统计") || q.contains("科研成果")) sc = scenarioOf("research_stats");
            else if (q.contains("基本信息采集") || q.contains("信息采集")) sc = scenarioOf("info_collect");
        }
        String query = sc != null && !q.contains(sc.title) ? sc.title + " " + q : q;
        // 口语化提问补充同义检索词，便于命中制度原文（如「我想处理请假」→ 请假/销假/考勤）
        if (q.contains("请假") || q.contains("休假") || q.contains("考勤")) {
            query = query + " 请假 销假 考勤 教职工 考勤管理规定";
        }

        // 0) 提问时按需取数：命中年度考核 / 教学科研 / 学业预警等意图时，取提问者本人实时数据（工具取数，失败静默降级）
        String personalCtx = "";
        try {
            personalCtx = teacherContext.buildContext(user, q, sc == null ? null : sc.key);
        } catch (Exception e) {
            log.warn("办事流个人数据取数失败: {}", e.getMessage());
        }

        // 1) 检索当前用户可读的制度知识库（公开已审核 + 本学院 + 本人 + 共享库）
        List<KbSearchService.Hit> hits = new ArrayList<>();
        String kbNotice = "";
        try {
            List<Long> kbIds = readableKbIds(user);
            if (!kbIds.isEmpty()) hits = searchService.search(kbIds, query, 5);
        } catch (Exception e) {
            log.warn("办事流知识库检索失败: {}", e.getMessage());
            kbNotice = "知识库检索暂不可用，以下为通用办理建议，请以主管部门最新通知为准。";
        }
        if (kbNotice.isEmpty() && hits.isEmpty()) {
            kbNotice = "知识库中暂未检索到该事项的直接制度依据，以下为通用办理建议，请以主管部门最新通知为准。";
        }

        // 2) 拼装参考上下文（[n] 与引用编号一一对应）
        List<Map<String, Object>> citations = new ArrayList<>();
        StringBuilder ctx = new StringBuilder();
        for (KbSearchService.Hit h : hits) {
            int no = citations.size() + 1;
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("no", no);
            c.put("type", h.type);
            c.put("doc", h.doc == null ? "" : h.doc);
            c.put("loc", h.loc == null ? "" : h.loc);
            c.put("q", h.q == null ? "" : h.q);
            c.put("a", h.a == null ? "" : h.a);
            String txt = h.txt == null ? "" : (h.txt.length() > 600 ? h.txt.substring(0, 600) : h.txt);
            c.put("txt", txt);
            citations.add(c);
            String body = "qa".equals(h.type) ? ("问：" + (h.q == null ? "" : h.q) + "\n答：" + (h.a == null ? "" : h.a)) : txt;
            ctx.append('[').append(no).append("] ").append(body).append("\n\n");
        }

        // 3) 大模型整理结构化指引（流式通道以获得更长读超时）
        String sys = "你是无锡职业技术大学办事指引助手，正在和教职工对话。请仅依据提供的参考资料整理办理指引，资料没有覆盖的内容不要编造，"
                + "可注明「以主管部门最新通知为准」。若提供了「提问者本人实时数据」，请在 summary 开头先用 1-2 句话自然结合这些具体数据直接回应用户"
                + "（如本人年度考核填报进度/考核结果、本人教学科研指标、学业预警人数），再说明办理规则；本人数据不是制度依据，不要编入 basis 编号，也不要编造未提供的数据。"
                + "只输出 JSON（不要 markdown 代码块），字段："
                + "{\"summary\":\"用 1-2 句话直接回应用户，概括相关制度规则要点与办理路径（像对话回复，不要空话）\","
                + "\"eligibility\":[\"相关政策规定与办理条件，尽量写明制度条款要点\"],\"materials\":[\"所需材料，逐条列出\"],"
                + "\"steps\":[\"办理步骤，含办理部门或线上入口（资料有则写）\"],\"cautions\":[\"注意事项与纪律要求\"],\"basis\":[引用的资料编号]}。"
                + "每个要点简洁具体，不要空话。若不清楚办事部门，不要杜撰部门名称，也不要杜撰制度名称或条款。";
        // 结合历史差评反馈：已由运营人员填写的改进说明，自动作为本次回答的改进要求（闭环优化）
        List<String> hints = feedbackHints(sc, q);
        if (!hints.isEmpty()) {
            sys += "\n用户反馈改进提示（内部参考，请在不改变事实依据的前提下落实以下改进，不要向用户提及“用户反馈”或内部改进说明）：\n- "
                    + String.join("\n- ", hints);
        }
        StringBuilder usr = new StringBuilder();
        usr.append("办理事项：").append(sc != null ? sc.title : "办事咨询").append("\n");
        usr.append("用户问题：").append(q).append("\n");
        if (personalCtx != null && !personalCtx.isEmpty()) {
            usr.append("提问者本人实时数据（工具取数，仅用于本次回答）：\n").append(personalCtx).append("\n");
        }
        if (!citations.isEmpty()) {
            usr.append("参考资料：\n").append(ctx);
        } else {
            usr.append("参考资料：无（请明确说明以下为通用建议，并提示以学校最新通知为准）\n");
        }

        Map<String, Object> guide = new LinkedHashMap<>();
        String raw;
        try {
            raw = llm.chatStream(sys, usr.toString(), r -> { }, d -> { });
        } catch (ContextExceededException e) {
            throw new BusinessException(400, e.getMessage());
        } catch (Exception e) {
            log.warn("办事流大模型生成失败: {}", e.getMessage());
            if (!citations.isEmpty()) {
                guide.put("summary", "已检索到相关制度依据，但 AI 整理暂不可用，请直接查阅下方引用原文。");
                guide.put("eligibility", Collections.emptyList());
                guide.put("materials", Collections.emptyList());
                guide.put("steps", Collections.emptyList());
                guide.put("cautions", Collections.singletonList("AI 指引生成暂不可用，请稍后重试或咨询主管部门。"));
            } else {
                throw new BusinessException(503, "AI 指引生成失败，请稍后重试");
            }
            raw = "";
        }
        if (!raw.isEmpty()) guide = parseGuide(raw);

        // 4) 关联填报模板（按事项名称运行时匹配）
        List<FormTemplate> templates = templateMapper.selectList(
                new LambdaQueryWrapper<FormTemplate>().eq(FormTemplate::getStatus, 1));
        FormTemplate tpl = sc == null ? null : matchTemplate(templates, sc.templateName);

        // 5) 落库
        OfficeGuide g = new OfficeGuide();
        g.setUserId(userId);
        g.setUserName(user.getUsername());
        g.setScenarioKey(sc == null ? null : sc.key);
        g.setQuestion(q);
        try {
            g.setGuideJson(om.writeValueAsString(guide));
            g.setCitationsJson(om.writeValueAsString(citations));
        } catch (Exception ignore) {
            g.setGuideJson("{}");
            g.setCitationsJson("[]");
        }
        g.setTemplateId(tpl == null ? null : tpl.getId());
        g.setTemplateName(tpl == null ? null : tpl.getName());
        g.setStatus("generated");
        LocalDateTime now = LocalDateTime.now();
        g.setCreatedAt(now);
        g.setUpdatedAt(now);
        guideMapper.insert(g);

        Map<String, Object> out = detailOf(g);
        out.put("notice", kbNotice);
        return out;
    }

    /** 可读知识库：公开且已审核、本学院已审核、本人私有、获 kb.manage 可读本学院；另加共享公共库。 */
    private List<Long> readableKbIds(SysUser user) {
        boolean manage = user.getId() != null && permissionService.has(user.getId(), "kb.manage");
        List<Kb> all = kbMapper.selectList(new LambdaQueryWrapper<Kb>());
        List<Long> ids = new ArrayList<>();
        for (Kb kb : all) {
            boolean owner = kb.getOwnerUserId() != null && kb.getOwnerUserId().equals(user.getId());
            boolean pub = "public".equals(kb.getVisibility()) && "ok".equals(kb.getStatus());
            boolean dept = "dept".equals(kb.getVisibility()) && "ok".equals(kb.getStatus())
                    && (manage || (user.getCollegeId() != null && user.getCollegeId().equals(kb.getDeptId())));
            boolean usable = owner || pub || dept;
            if (!usable) continue;
            // 注意：kb.chunk_count 可能是历史未同步的 0（制度库实际已有分块），不能据此跳过，空库由检索层自动忽略
            ids.add(kb.getId());
        }
        return ids;
    }

    /** 解析模型返回的 JSON；不规整时按小标题/行做兜底结构化，保证页面始终可渲染。 */
    public Map<String, Object> parseGuide(String raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        String txt = raw == null ? "" : raw.trim();
        int a = txt.indexOf('{');
        int b = txt.lastIndexOf('}');
        if (a >= 0 && b > a) {
            try {
                JsonNode root = om.readTree(txt.substring(a, b + 1));
                out.put("summary", text(root, "summary"));
                out.put("eligibility", strList(root.get("eligibility")));
                out.put("materials", strList(root.get("materials")));
                out.put("steps", strList(root.get("steps")));
                out.put("cautions", strList(root.get("cautions")));
                out.put("basis", intList(root.get("basis")));
                if (!String.valueOf(out.get("summary")).isEmpty() || !((List<?>) out.get("steps")).isEmpty()
                        || !((List<?>) out.get("materials")).isEmpty()) {
                    return out;
                }
            } catch (Exception ignore) {
                // 走下方纯文本兜底
            }
        }
        // 兜底：按行归类
        List<String> eligibility = new ArrayList<>();
        List<String> materials = new ArrayList<>();
        List<String> steps = new ArrayList<>();
        List<String> cautions = new ArrayList<>();
        String section = "summary";
        List<String> summaryLines = new ArrayList<>();
        if (!txt.isEmpty()) {
            for (String line : txt.replace("\r", "").split("\n")) {
                String s = line.trim();
                if (s.isEmpty()) continue;
                if (s.matches("^[#*\\-\\s]*.*(办理条件|申报条件|适用条件|申请条件).*[:：]?$")) { section = "eligibility"; continue; }
                if (s.matches("^[#*\\-\\s]*.*(材料清单|所需材料|提交材料|申报材料).*[:：]?$")) { section = "materials"; continue; }
                if (s.matches("^[#*\\-\\s]*.*(办理步骤|办理流程|办理步骤|申报流程|操作步骤).*[:：]?$")) { section = "steps"; continue; }
                if (s.matches("^[#*\\-\\s]*.*(注意事项|温馨提示|说明|其他).*[:：]?$")) { section = "cautions"; continue; }
                String clean = s.replaceFirst("^[#*\\-•·\\d]+[.、)）\\s]*", "").trim();
                if (clean.isEmpty()) continue;
                if ("eligibility".equals(section)) eligibility.add(clean);
                else if ("materials".equals(section)) materials.add(clean);
                else if ("steps".equals(section)) steps.add(clean);
                else if ("cautions".equals(section)) cautions.add(clean);
                else summaryLines.add(clean);
            }
        }
        String summary = summaryLines.isEmpty() ? "已根据参考资料整理办理指引" : joinLimit(summaryLines, " ", 300);
        if (steps.isEmpty() && !summaryLines.isEmpty()) {
            steps.addAll(summaryLines);
        }
        out.put("summary", summary);
        out.put("eligibility", eligibility);
        out.put("materials", materials);
        out.put("steps", steps);
        out.put("cautions", cautions);
        out.put("basis", Collections.emptyList());
        return out;
    }

    private static String text(JsonNode root, String field) {
        JsonNode n = root.get(field);
        return n == null || n.isNull() ? "" : n.asText("").trim();
    }

    private static List<String> strList(JsonNode n) {
        List<String> out = new ArrayList<>();
        if (n == null || n.isNull()) return out;
        if (n.isArray()) {
            for (JsonNode x : n) {
                String s = x.isTextual() ? x.asText("").trim() : (x.isObject() ? x.toString() : x.asText("").trim());
                if (!s.isEmpty()) out.add(s);
            }
        } else if (n.isTextual()) {
            String s = n.asText("").trim();
            if (!s.isEmpty()) {
                for (String line : s.split("\n")) {
                    String t = line.replaceFirst("^[\\d]+[.、)）\\s]*", "").trim();
                    if (!t.isEmpty()) out.add(t);
                }
            }
        }
        return out;
    }

    private static List<Integer> intList(JsonNode n) {
        List<Integer> out = new ArrayList<>();
        if (n == null || !n.isArray()) return out;
        for (JsonNode x : n) {
            if (x.isNumber()) out.add(x.asInt());
            else {
                try { out.add(Integer.parseInt(x.asText("").replaceAll("[^0-9]", ""))); } catch (Exception ignore) {}
            }
        }
        return out;
    }

    private static String joinLimit(List<String> lines, String joiner, int max) {
        StringBuilder sb = new StringBuilder();
        for (String s : lines) {
            if (sb.length() > 0) sb.append(joiner);
            sb.append(s);
            if (sb.length() >= max) break;
        }
        return sb.length() > max ? sb.substring(0, max) : sb.toString();
    }

    public Map<String, Object> markStarted(Long userId, Long id) {
        OfficeGuide g = requireOwned(userId, id);
        if (g.getTemplateId() == null) throw new BusinessException(400, "该事项暂未关联可填报模板，请先在智能填报中选择模板");
        if ("generated".equals(g.getStatus())) {
            g.setStatus("started");
            g.setUpdatedAt(LocalDateTime.now());
            guideMapper.updateById(g);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("templateId", g.getTemplateId());
        out.put("templateName", g.getTemplateName());
        out.put("status", g.getStatus());
        return out;
    }

    public Map<String, Object> markDone(Long userId, Long id) {
        OfficeGuide g = requireOwned(userId, id);
        g.setStatus("done");
        g.setUpdatedAt(LocalDateTime.now());
        guideMapper.updateById(g);
        return summaryOf(g);
    }

    /** 提交/修改办事回答反馈：1 有帮助，-1 没帮助（可带原因标签与补充说明）。 */
    public Map<String, Object> submitFeedback(Long userId, Long id, Integer feedback, String reason, String note) {
        if (feedback == null || (feedback != 1 && feedback != -1)) throw new BusinessException(400, "反馈类型无效");
        OfficeGuide g = requireOwned(userId, id);
        String r = reason == null ? "" : reason.trim();
        String n = note == null ? "" : note.trim();
        if (r.length() > 120) r = r.substring(0, 120);
        if (n.length() > 1000) n = n.substring(0, 1000);
        if (feedback == 1) { r = ""; n = ""; }
        LocalDateTime now = LocalDateTime.now();
        g.setFeedback(feedback);
        g.setFeedbackReason(r);
        g.setFeedbackNote(n);
        g.setFeedbackAt(now);
        g.setFeedbackHandled(0);
        g.setFeedbackHandleNote(null);
        g.setFeedbackHandledBy(null);
        g.setFeedbackHandledAt(null);
        g.setUpdatedAt(now);
        // 使用 UpdateWrapper 显式更新 null 字段，避免修改反馈后残留旧的处理说明
        guideMapper.update(null, new LambdaUpdateWrapper<OfficeGuide>()
                .eq(OfficeGuide::getId, g.getId())
                .set(OfficeGuide::getFeedback, feedback)
                .set(OfficeGuide::getFeedbackReason, r)
                .set(OfficeGuide::getFeedbackNote, n)
                .set(OfficeGuide::getFeedbackAt, now)
                .set(OfficeGuide::getFeedbackHandled, 0)
                .set(OfficeGuide::getFeedbackHandleNote, null)
                .set(OfficeGuide::getFeedbackHandledBy, null)
                .set(OfficeGuide::getFeedbackHandledAt, null)
                .set(OfficeGuide::getUpdatedAt, now));
        Map<String, Object> out = summaryOf(g);
        out.put("ok", true);
        return out;
    }

    /** 读取已处理差评中人工填写的改进说明，用于优化后续同类问题的回答（场景相同或问题相似）。 */
    private List<String> feedbackHints(Scenario sc, String q) {
        List<String> hints = new ArrayList<>();
        try {
            List<OfficeGuide> rows = guideMapper.selectList(new LambdaQueryWrapper<OfficeGuide>()
                    .eq(OfficeGuide::getFeedback, -1)
                    .eq(OfficeGuide::getFeedbackHandled, 1)
                    .isNotNull(OfficeGuide::getFeedbackHandleNote)
                    .orderByDesc(OfficeGuide::getFeedbackHandledAt)
                    .last("LIMIT 30"));
            for (OfficeGuide row : rows) {
                String note = row.getFeedbackHandleNote() == null ? "" : row.getFeedbackHandleNote().trim();
                if (note.isEmpty() || note.startsWith("已转知识库补充任务")) continue;
                boolean sameSc = sc != null && row.getScenarioKey() != null && sc.key.equals(row.getScenarioKey());
                boolean similar = bigramOverlap(q, row.getQuestion()) >= 2;
                if (!sameSc && !similar) continue;
                String h = "类似问题「" + truncate(row.getQuestion(), 60) + "」的改进说明：" + truncate(note, 240);
                if (!hints.contains(h)) hints.add(h);
                if (hints.size() >= 3) break;
            }
        } catch (Exception e) {
            log.warn("读取办事反馈改进说明失败: {}", e.getMessage());
        }
        return hints;
    }

    private static int bigramOverlap(String a, String b) {
        String x = cleanChars(a);
        String y = cleanChars(b);
        if (x.length() < 2 || y.length() < 2) return 0;
        java.util.Set<String> set = new java.util.HashSet<>();
        for (int i = 0; i < x.length() - 1; i++) set.add(x.substring(i, i + 2));
        int hit = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < y.length() - 1; i++) {
            String bg = y.substring(i, i + 2);
            if (set.contains(bg) && seen.add(bg)) hit++;
        }
        return hit;
    }

    private static String cleanChars(String s) {
        if (s == null) return "";
        return s.replaceAll("[^0-9A-Za-z\\p{IsHan}]", "").toLowerCase();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }
}
