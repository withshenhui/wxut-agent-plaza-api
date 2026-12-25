package com.wxut.agentplaza.service.industry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.entity.SysCollege;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.form.FormLlmService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 行业资讯助手：SSE 对话（native-industry）。
 * 事件协议与 native-employment 一致（tool/text/done/error），另发 news 事件（资讯卡片）。
 * 流程：寒暄分流 → 解析域/时间窗（无域则按登录人学院默认）→ 检索资讯 → news 卡片 → LLM 要点综述（[n] 引用）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IndustryChatService {

    private final IndustryService industryService;
    private final SysUserMapper userMapper;
    private final SysCollegeMapper collegeMapper;
    private final FormLlmService llm;
    private final com.wxut.agentplaza.service.quota.QuotaService quotaService;
    private final com.wxut.agentplaza.mapper.AgentMapper agentMapper;
    private final ObjectMapper om = new ObjectMapper();

    /** 名字单一来源=agent.name（后台「智能体管理」可改，全链路传播）；查不到回落默认 */
    private String agentName() {
        try {
            com.wxut.agentplaza.entity.Agent a = agentMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<com.wxut.agentplaza.entity.Agent>()
                            .eq("agent_type", "native-industry").last("LIMIT 1"));
            if (a != null && a.getName() != null && !a.getName().isEmpty()) return a.getName();
        } catch (Exception ignore) {}
        return "行业指令智能体";
    }

    private static final Pattern GREET = Pattern.compile("^(你好|您好|hi|hello|在吗|嗨|哈喽|早上好|中午好|下午好|晚上好)[!！。~～\\s]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern META = Pattern.compile("(你是谁|你叫什么|介绍一下你|能做什么|有什么功能|怎么用)");

    /** 从问句解析时间窗（天） */
    static int daysOf(String q) {
        if (q.contains("今天") || q.contains("今日")) return 1;
        if (q.contains("本周") || q.contains("这周") || q.contains("一周")) return 7;
        if (q.contains("本月") || q.contains("这个月")) return 30;
        return 14;
    }

    /** 从问句解析行业域（关键词/域名命中）；未命中返回 null */
    static String domainOf(String q, List<Map<String, Object>> domains) {
        for (Map<String, Object> d : domains) {
            String name = String.valueOf(d.get("name"));
            if (q.contains(name)) return (String) d.get("code");
            Object kws = d.get("keywords");
            if (kws instanceof List) {
                for (Object k : (List<?>) kws) {
                    String ks = String.valueOf(k);
                    if (ks.length() >= 2 && q.contains(ks)) return (String) d.get("code");
                }
            }
        }
        return null;
    }

    public void chat(String q, Long userId, SseEmitter emitter) throws Exception {
        SysUser u = userId == null ? null : userMapper.selectById(userId);
        if (u == null) {
            emitter.send(SseEmitter.event().name("error").data(om.writeValueAsString(
                    java.util.Collections.singletonMap("message", "请先登录后使用" + agentName()))));
            emitter.complete();
            return;
        }
        // 每日 token 配额预检（超额抛 QuotaExceededException → 控制器 catch 发结构化 error）
        quotaService.assertNotExhausted(userId, u.getRole());
        if (GREET.matcher(q.trim()).matches() || META.matcher(q).find()) {
            emitter.send(SseEmitter.event().name("tool").data("{\"message\":\"思考中…\"}"));
            String intro = "你好呀～我是**" + agentName() + "**。我按学校专业集群聚合行业公开资讯（智能制造、物联网、集成电路、机器人与具身智能等），"
                    + "可以帮你查行业动态、政策与技术趋势，并给出**要点综述**，每条都附原文链接。\n\n"
                    + "你可以直接说：\n- “智能制造最近有什么动态”\n- “集成电路本周要闻”\n- “机器人行业最近的政策”";
            for (String piece : intro.split("(?<=。|？|\\n)")) {
                if (piece.trim().isEmpty()) continue;
                emitter.send(SseEmitter.event().name("text").data("{\"data\":" + om.writeValueAsString(piece) + "}"));
            }
            emitter.send(SseEmitter.event().name("done").data("{}"));
            emitter.complete();
            return;
        }

        List<Map<String, Object>> domains = industryService.domains();
        String domain = domainOf(q, domains);
        if (domain == null && u.getCollegeId() != null) {
            SysCollege c = collegeMapper.selectById(u.getCollegeId());
            if (c != null) domain = industryService.collegeDomain(c.getCode());
        }
        int days = daysOf(q);
        emitter.send(SseEmitter.event().name("tool").data("{\"message\":\"正在检索行业资讯…\"}"));

        Map<String, Object> res = industryService.searchNews(domain, null, days, 1, 8);
        @SuppressWarnings("unchecked")
        List<com.wxut.agentplaza.entity.IndNews> list = (List<com.wxut.agentplaza.entity.IndNews>) res.get("list");
        List<Map<String, Object>> cards = new ArrayList<Map<String, Object>>();
        int n = 1;
        for (com.wxut.agentplaza.entity.IndNews it : list) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("n", n++);
            m.put("id", it.getId());
            m.put("title", it.getTitle());
            m.put("summary", it.getSummary());
            m.put("url", it.getUrl());
            m.put("sourceName", it.getSourceName());
            m.put("domain", it.getDomain());
            m.put("publishDate", it.getPublishDate() == null ? null : it.getPublishDate().toString());
            m.put("importance", it.getImportance());
            cards.add(m);
        }
        emitter.send(SseEmitter.event().name("news").data(om.writeValueAsString(cards)));

        if (cards.isEmpty()) {
            String domName = domain == null ? "全部行业域" : domain;
            String empty = "近 " + days + " 天" + (domain == null ? "" : "「" + domName + "」域") + "暂无新资讯入库。"
                    + "可以换个时间窗（如“本月”）、换个行业域再问，或稍后再试——采集器每 30 分钟更新一轮。";
            emitter.send(SseEmitter.event().name("text").data("{\"data\":" + om.writeValueAsString(empty) + "}"));
            emitter.send(SseEmitter.event().name("done").data("{}"));
            emitter.complete();
            return;
        }

        String sys = "你是无锡职业技术大学的「" + agentName() + "」。请基于给定的资讯列表写一段**要点综述**（3-6 句）："
                + "归纳本批资讯的主要动向，引用具体资讯时用 [n] 标注（n 为列表中的序号）。"
                + "严禁编造列表之外的信息；不要逐条复述标题与摘要（卡片已展示）。"
                + "最后一句固定为：资讯来自公开行业渠道，仅供参考，以原文为准。直接输出正文，不要标题。";
        String user = "时间窗：近" + days + "天\n资讯列表：" + om.writeValueAsString(cards);

        final SseEmitter em = emitter;
        try {
            llm.chatStream(sys, user, new java.util.function.Consumer<String>() {
                public void accept(String delta) {
                    try {
                        em.send(SseEmitter.event().name("text").data("{\"data\":" + om.writeValueAsString(delta) + "}"));
                    } catch (Exception ignore) {
                    }
                }
            }, userId);
        } catch (com.wxut.agentplaza.exception.ContextExceededException e) {
            try {
                em.send(SseEmitter.event().name("error").data(com.wxut.agentplaza.exception.ContextExceededException.sseData()));
            } catch (Exception ignore) {}
            emitter.complete();
            return;
        }
        emitter.send(SseEmitter.event().name("done").data("{}"));
        emitter.complete();
    }
}