package com.wxut.agentplaza.service.office;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wxut.agentplaza.controller.SceneInsightController;
import com.wxut.agentplaza.entity.FormRecord;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.FormRecordMapper;
import com.wxut.agentplaza.service.form.FormWarehouseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * AI 办事「提问时按需取数」工具集（教师个人维度，对应三类信息）：
 * <ul>
 *   <li>teacher_annual_fill_status —— 本人年度考核登记表最近填报状态（本地 form_record，仅查本人）</li>
 *   <li>teacher_teaching_research_metrics —— 本人教学评价 / 科研业绩档案（数仓 FormWarehouseService，仅按本人工号）</li>
 *   <li>academic_warning_overview —— 学业预警概况（与数据洞察工作台同口径，按权限 + 数据范围收窄）</li>
 * </ul>
 * 只在用户提问命中对应意图时调用，生成「提问者本人实时数据」上下文注入大模型回答；
 * 任一工具失败静默降级为空，不影响原有办事指引生成。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TeacherContextService {

    private final FormRecordMapper recordMapper;
    private final FormWarehouseService warehouseService;
    private final SceneInsightController sceneInsight;

    public String buildContext(SysUser user, String question, String scenarioKey) {
        if (user == null) return "";
        String q = question == null ? "" : question;
        boolean annual = "annual_review".equals(scenarioKey) || any(q,
                "年度考核", "考核登记", "考核表", "考核结果");
        boolean academic = any(q,
                "学业预警", "预警", "挂科", "红灯", "黄灯", "绿灯", "不及格");
        boolean metrics = "research_stats".equals(scenarioKey) || "title_review".equals(scenarioKey)
                || annual || any(q,
                "科研", "论文", "专利", "课题", "项目", "经费", "成果", "业绩",
                "评教", "教学评价", "督导", "同行", "职称");

        List<String> sections = new ArrayList<>();
        List<String> tools = new ArrayList<>();
        Map<String, Object> profile = null;
        if (metrics || annual) {
            try {
                String name = user.getNickname() == null || user.getNickname().isEmpty()
                        ? user.getUsername() : user.getNickname();
                profile = warehouseService.getProfile(user.getUsername(), name);
                tools.add("teacher_teaching_research_metrics");
            } catch (Exception e) {
                log.warn("AI办事取数失败 teacher_teaching_research_metrics: {}", e.getMessage());
            }
        }
        if (annual) {
            try {
                sections.add(annualSection(user, profile));
                tools.add("teacher_annual_fill_status");
            } catch (Exception e) {
                log.warn("AI办事取数失败 teacher_annual_fill_status: {}", e.getMessage());
            }
        }
        if (metrics) {
            try {
                String s = metricsSection(profile);
                if (!s.isEmpty()) sections.add(s);
            } catch (Exception e) {
                log.warn("AI办事取数整理失败 teacher_teaching_research_metrics: {}", e.getMessage());
            }
        }
        if (academic) {
            try {
                Map<String, Object> ac = sceneInsight.academicOverviewForUser(user.getId());
                if (ac != null) {
                    tools.add("academic_warning_overview");
                    sections.add("学业预警概况（" + ac.get("scope") + "，" + ac.get("dataDate")
                            + " 学期，最近完整学期）：红灯（挂科 ≥3 门）" + ac.get("hi") + " 人，黄灯（挂科 2 门）"
                            + ac.get("mid") + " 人，绿灯（挂科 1 门且均分 <65）" + ac.get("watch")
                            + " 人，纳入统计 " + ac.get("eligible") + " 人。");
                } else {
                    sections.add("学业预警数据：当前账号无学业预警分析权限或未关联学院数据范围，无法提供具体人数（可提示联系管理员开通 insight.academic 权限）。");
                }
            } catch (Exception e) {
                log.warn("AI办事取数失败 academic_warning_overview: {}", e.getMessage());
            }
        }
        if (!tools.isEmpty()) {
            log.info("AI办事按需取数 tools={} userId={}", tools, user.getId());
        }
        return String.join("\n", sections);
    }

    private String annualSection(SysUser user, Map<String, Object> profile) {
        List<FormRecord> recs = recordMapper.selectList(new LambdaQueryWrapper<FormRecord>()
                .eq(FormRecord::getCreatedBy, user.getUsername())
                .like(FormRecord::getTemplateName, "年度考核")
                .orderByDesc(FormRecord::getId)
                .last("LIMIT 1"));
        StringBuilder sb = new StringBuilder();
        if (recs == null || recs.isEmpty()) {
            sb.append("年度考核登记表填报：本人暂无填报记录（尚未开始，可在教师大厅「智能填报」进入年度考核登记表填报）。");
        } else {
            FormRecord r = recs.get(0);
            String st = "done".equals(r.getStatus()) ? "已完成"
                    : ("draft".equals(r.getStatus()) ? "进行中" : "待补充");
            int fill = r.getFillCount() == null ? 0 : r.getFillCount();
            int total = r.getTotalCount() == null ? 0 : r.getTotalCount();
            sb.append("年度考核登记表填报：最近一次记录「").append(r.getName() == null ? "年度考核登记表" : r.getName())
                    .append("」状态「").append(st).append("」，已填 ").append(fill).append("/").append(total)
                    .append(" 项，最近更新 ").append(fmt(r.getUpdatedAt()))
                    .append("（可在教师大厅「智能填报记录」中继续填报或导出）。");
        }
        String kh = assessText(profile);
        if (!kh.isEmpty()) sb.append("\n年度考核结果（数仓）：").append(kh).append("。");
        return sb.toString();
    }

    private String metricsSection(Map<String, Object> p) {
        if (p == null) return "";
        if (Boolean.TRUE.equals(p.get("_fallback")) || Boolean.TRUE.equals(p.get("_down"))) {
            return "本人教学科研档案：数仓暂未获取到本人档案数据（工号 " + nz(p.get("zgh")) + "），如需请以科研/教务系统为准。";
        }
        List<String> parts = new ArrayList<>();
        if (ok(p.get("pjS"))) parts.add("近三年学生评教均分 " + p.get("pjS") + " 分");
        if (ok(p.get("pjD"))) parts.add("督导评教 " + p.get("pjD") + " 分");
        if (ok(p.get("pjT"))) parts.add("同行评教 " + p.get("pjT") + " 分");
        if (ok(p.get("lwA")) || ok(p.get("lwF"))) {
            parts.add("论文参与 " + n(p.get("lwA")) + " 篇（第一作者 " + n(p.get("lwF")) + " 篇）");
        }
        if (ok(p.get("zlF")) || ok(p.get("zlJ"))) {
            parts.add("专利第一发明人 " + n(p.get("zlF")) + " 项、参与 " + n(p.get("zlJ")) + " 项");
        }
        if (ok(p.get("hxF")) || ok(p.get("hxJ"))) {
            parts.add("横向项目负责 " + n(p.get("hxF")) + " 项、参与 " + n(p.get("hxJ")) + " 项");
        }
        if (ok(p.get("zxJ"))) parts.add("纵向项目参与 " + n(p.get("zxJ")) + " 项");
        if (ok(p.get("jf"))) parts.add("横向到账经费 " + p.get("jf") + " 万元");
        String kh = assessText(p);
        if (!kh.isEmpty()) parts.add(kh);
        if (parts.isEmpty()) return "本人教学科研档案：暂无数仓记录。";
        return "本人教学科研档案（数仓，工号 " + nz(p.get("zgh")) + "）：" + String.join("；", parts) + "。";
    }

    private String assessText(Map<String, Object> p) {
        if (p == null) return "";
        for (String[] yk : new String[][]{{"kh2025", "2025"}, {"kh2024", "2024"}, {"kh2023", "2023"}}) {
            Object v = p.get(yk[0]);
            if (ok(v)) return yk[1] + " 年度考核结果「" + v + "」";
        }
        return "";
    }

    private static boolean any(String q, String... kws) {
        for (String k : kws) if (q.contains(k)) return true;
        return false;
    }

    private static boolean ok(Object v) {
        return v != null && !String.valueOf(v).trim().isEmpty();
    }

    private static String nz(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static int n(Object v) {
        if (!ok(v)) return 0;
        try { return (int) Math.round(Double.parseDouble(String.valueOf(v).trim())); }
        catch (Exception e) { return 0; }
    }

    private static String fmt(java.time.LocalDateTime t) {
        return t == null ? "未知" : t.toString().replace('T', ' ').replaceAll("\\.\\d+$", "");
    }
}
