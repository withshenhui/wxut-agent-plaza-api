package com.wxut.agentplaza.service.oa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.service.form.FormLlmService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按现有制度智能体 9 个分类库（kb 13-21）做自动归类：
 * 先关键词加权规则，低置信度时用后台已配置的大模型兜底；记录依据/置信度，后台可人工改分类。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OaClassifyService {

    private static final ObjectMapper OM = new ObjectMapper();

    public static final Map<String, Long> LABEL_KB;
    public static final Map<String, String> KB_NAMES;
    public static final List<String> LABELS;

    static {
        Map<String, Long> m = new LinkedHashMap<String, Long>();
        m.put("党建与思政", 13L);
        m.put("教育教学管理", 14L);
        m.put("科技研发", 15L);
        m.put("社会服务", 16L);
        m.put("财务与资产管理", 17L);
        m.put("人事管理", 18L);
        m.put("服务保障", 19L);
        m.put("民主监督", 20L);
        m.put("信息中心最新制度", 21L);
        LABEL_KB = Collections.unmodifiableMap(m);
        LABELS = Collections.unmodifiableList(new ArrayList<String>(m.keySet()));
        Map<String, String> n = new LinkedHashMap<String, String>();
        n.put("党建与思政", "党建与思政制度库");
        n.put("教育教学管理", "教育教学管理制度库");
        n.put("科技研发", "科技研发制度库");
        n.put("社会服务", "社会服务制度库");
        n.put("财务与资产管理", "财务与资产管理制度库");
        n.put("人事管理", "人事管理制度库");
        n.put("服务保障", "服务保障制度库");
        n.put("民主监督", "民主监督制度库");
        n.put("信息中心最新制度", "信息中心制度库");
        KB_NAMES = Collections.unmodifiableMap(n);
    }

    private final FormLlmService llm;

    public static class Classification {
        public String label;
        public Long kbId;
        public int score;
        public String basis;
        public String method;
    }

    private static class Rule {
        final String label;
        final List<String> kws = new ArrayList<String>();
        Rule(String label, String... words) { this.label = label; this.kws.addAll(Arrays.asList(words)); }
    }

    private static final List<Rule> RULES = new ArrayList<Rule>();
    static {
        Rule r13 = new Rule("党建与思政",
                "党委", "党建", "党支部", "党组织", "党员", "巡察", "纪检", "廉政", "廉洁", "从严治党",
                "意识形态", "思政", "思想政治", "统一战线", "统战", "理论学习", "中心组", "三会一课",
                "第一议题", "三重一大", "议事规则", "校长办公会", "党委会", "新闻发言人", "宣传思想",
                "党代会", "主题教育", "作风", "党风廉政建设");
        Rule r14 = new Rule("教育教学管理",
                "教学", "课程", "学分", "学籍", "考试", "招生", "专业", "培养方案", "学生", "实习",
                "教研", "教材", "美育", "体育", "奖学金", "助学金", "评教", "教学质量", "社区建设",
                "心理健康", "就业创业", "创新创业", "产教融合", "虚拟教研室", "学业", "学位", "毕业",
                "转专业", "补修", "开卷", "教学管理", "教育管理", "教研室", "实训教学", "技能大赛",
                "评优", "评先", "辅导员", "班主任", "宿舍文化", "第二课堂");
        Rule r15 = new Rule("科技研发",
                "科研", "课题", "专利", "学术", "论文", "科技成果", "成果转化", "研究", "技术转移",
                "纵向", "横向", "包干制", "创新团队", "科研诚信", "学术委员会", "应用技术研究所",
                "科技", "研发", "技术服务", "知识产权", "软件著作权", "科研经费", "项目验收");
        Rule r16 = new Rule("社会服务",
                "社会服务", "校企合作", "产业学院", "捐赠", "继续教育", "非学历", "培训", "社区教育",
                "银龄", "教学点", "国际合作", "合作办学", "留学生", "社会培训", "学历继续教育",
                "产教融合体", "职教集团", "对口支援", "乡村振兴", "社区学院");
        Rule r17 = new Rule("财务与资产管理",
                "财务", "经费", "资产", "预算", "差旅", "采购", "招标", "合同", "票据", "创收",
                "专项资金", "内部控制", "审计", "实验实训室", "实训室", "实验室", "固定资产", "报销",
                "收费", "政府采购", "劳务酬金", "招标投标", "资产管理", "财务报销", "经费管理",
                "经费使用", "项目资金", "资金管理", "设备采购", "房产", "土地", "无形资产");
        Rule r18 = new Rule("人事管理",
                "人事", "教师", "人才", "岗位", "职称", "招聘", "聘任", "聘用", "考核", "绩效",
                "工资", "薪酬", "社保", "公积金", "考勤", "师德师风", "双师型", "客座教授",
                "兼职教师", "博士", "劳资", "进修", "访学", "退休", "干部", "产业教授", "产业导师",
                "青蓝工程", "蠡湖人才", "师资", "育人", "教师队伍", "人才引进", "岗位设置", "评聘");
        Rule r19 = new Rule("服务保障",
                "安全", "保密", "信息化", "网络", "图书", "档案", "基建", "后勤", "保卫", "消防",
                "值班", "会议", "接待", "节能", "食堂", "宿舍", "校园", "物业", "维修", "设备",
                "医疗", "卫生", "车辆", "用车", "创业园", "报告厅", "场馆", "网站", "数据安全",
                "网络安全", "信息化项目", "外包", "公共区域", "绿化", "水电", "应急", "预案",
                "平安", "基建档案", "声像档案", "图书文献", "电子资源", "借阅", "会议室", "校园管理",
                "后勤保障", "安全稳定", "实验室安全", "校舍", "房产维修", "资产维修");
        Rule r20 = new Rule("民主监督",
                "关工委", "教代会", "工会", "民主监督", "提案", "妇委会", "教职工代表", "民主管理",
                "校务公开", "教职工代表大会");
        Rule r21 = new Rule("信息中心最新制度",
                "信息中心", "信息化与数据服务中心", "数据服务中心", "信息中心制度");
        RULES.addAll(Arrays.asList(r13, r14, r15, r16, r17, r18, r19, r20, r21));
    }

    /** 纯规则判定（不做网络/LLM 调用），用于预演列表。 */
    public Classification classifyRule(String title, String core) {
        return classify(title, core, null, false);
    }

    /**
     * 自动分类。allowLlm=true 且规则弱命中时，用正文片段调大模型兜底（仅自动入库文档调用）。
     */
    public Classification classify(String title, String core, String sampleText, boolean allowLlm) {
        String text = ((title == null ? "" : title) + " " + (core == null ? "" : core)).toLowerCase();
        int best = -1, second = -1, bestIdx = -1;
        List<List<String>> hits = new ArrayList<List<String>>();
        int[] scores = new int[RULES.size()];
        for (int i = 0; i < RULES.size(); i++) {
            Rule r = RULES.get(i);
            List<String> hs = new ArrayList<String>();
            int s = 0;
            for (String kw : r.kws) {
                if (text.contains(kw)) { s += 4; hs.add(kw); }
            }
            scores[i] = s;
            hits.add(hs);
            if (s > best) { second = best; best = s; bestIdx = i; }
            else if (s > second) { second = s; }
        }
        Classification c = new Classification();
        if (best > 0 && bestIdx >= 0) {
            Rule r = RULES.get(bestIdx);
            int conf = 45 + best * 5 - Math.max(0, second) * 3;
            if (best < 4) conf = Math.min(conf, 55);
            if (best == second) conf = Math.min(conf, 45);
            if (conf < 35) conf = 35;
            if (conf > 95) conf = 95;
            c.label = r.label;
            c.kbId = LABEL_KB.get(r.label);
            c.score = conf;
            c.method = "rule";
            List<String> hs = hits.get(bestIdx);
            StringBuilder b = new StringBuilder("命中关键词：");
            for (int i = 0; i < Math.min(5, hs.size()); i++) {
                if (i > 0) b.append("、");
                b.append(hs.get(i));
            }
            c.basis = b.toString();
            boolean weak = best < 4 || (second > 0 && best - second < 2);
            if (allowLlm && weak && sampleText != null && !sampleText.trim().isEmpty()) {
                Classification llmC = classifyByLlm(title, core, sampleText);
                if (llmC != null) return llmC;
            }
            return c;
        }
        if (allowLlm && sampleText != null && !sampleText.trim().isEmpty()) {
            Classification llmC = classifyByLlm(title, core, sampleText);
            if (llmC != null) return llmC;
        }
        c.label = null;
        c.kbId = null;
        c.score = 0;
        c.method = "rule";
        c.basis = "规则未命中";
        return c;
    }

    private Classification classifyByLlm(String title, String core, String sampleText) {
        try {
            if (llm == null || !llm.cfg().ready()) return null;
            StringBuilder cats = new StringBuilder();
            for (String l : LABELS) cats.append("- ").append(l).append("\n");
            String sample = sampleText.length() > 1200 ? sampleText.substring(0, 1200) : sampleText;
            String system = "你是高校制度文档分类助手。请从下列分类中选择唯一最匹配的一项：\n" + cats
                    + "只输出一行 JSON：{\"category\":\"分类名\",\"reason\":\"20字内依据\"}，不要输出其他内容。";
            String user = "标题：" + title + "\n核心制度名：" + core + "\n正文片段：" + sample;
            String resp = llm.chat(system, user);
            if (resp == null) return null;
            int a = resp.indexOf('{'), b = resp.lastIndexOf('}');
            if (a < 0 || b <= a) return null;
            JsonNode n = OM.readTree(resp.substring(a, b + 1));
            String cat = n.path("category").asText("");
            if (!LABEL_KB.containsKey(cat)) {
                for (String l : LABELS) {
                    if (cat.contains(l)) { cat = l; break; }
                }
            }
            if (!LABEL_KB.containsKey(cat)) return null;
            Classification c = new Classification();
            c.label = cat;
            c.kbId = LABEL_KB.get(cat);
            c.score = 82;
            c.method = "llm";
            String reason = n.path("reason").asText("");
            c.basis = "大模型判定" + (reason.isEmpty() ? "" : "：" + (reason.length() > 120 ? reason.substring(0, 120) : reason));
            return c;
        } catch (Exception e) {
            log.warn("oa classify llm fallback skipped: {}", e.getMessage());
            return null;
        }
    }
}
