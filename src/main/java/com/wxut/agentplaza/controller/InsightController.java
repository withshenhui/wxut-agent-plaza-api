package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.config.WarehouseJdbcProvider;
import com.wxut.agentplaza.entity.ChatUsage;
import com.wxut.agentplaza.entity.InsightView;
import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.mapper.ChatUsageMapper;
import com.wxut.agentplaza.mapper.InsightViewMapper;
import com.wxut.agentplaza.mapper.KbChunkMapper;
import com.wxut.agentplaza.mapper.KbFileMapper;
import com.wxut.agentplaza.mapper.KbMapper;
import com.wxut.agentplaza.mapper.SysConfigMapper;
import com.wxut.agentplaza.service.PermissionService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 数据洞察 · 公开总览（真实数据源，不写死）：
 *  - 在校生：只读学籍数仓 usr_gxai.t_bzks（sfzx='01' 在校）
 *  - 近 7 天对话（按天）：chat_usage 按日累计（前端每次对话上报）
 *  - 学院活跃度 / 场景分布：agent.visit_count 按 学院 / 分类 聚合
 */
@Tag(name = "数据洞察-总览")
@Slf4j
@RestController
@RequestMapping("/api/v1/insight")
@RequiredArgsConstructor
public class InsightController {

    private final ChatUsageMapper chatUsageMapper;
    private final InsightViewMapper insightViewMapper;
    /** 知识库规模：kb / kb_file / kb_chunk 三表真实计数（数据洞察概览 KPI） */
    private final KbMapper kbMapper;
    private final KbFileMapper kbFileMapper;
    private final KbChunkMapper kbChunkMapper;
    /** MCP 工具总数配置（sys_config.stats.mcp_tools，缺省 84） */
    private final SysConfigMapper sysConfigMapper;
    private final PermissionService permissionService;

    @Autowired
    private WarehouseJdbcProvider warehouseProvider;

    /** 对话上报（前端每完成一次对话调用，fire-and-forget） */
    @PostMapping("/track-chat")
    @Operation(summary = "上报一次智能体对话（按天累计）")
    public Result<Void> trackChat(@RequestBody(required = false) Map<String, Object> body) {
        try {
            if (body == null || body.get("agentId") == null) return Result.success();
            Long aid = Long.valueOf(String.valueOf(body.get("agentId")));
            ChatUsage u = new ChatUsage();
            u.setAgentId(aid);
            u.setStatDate(LocalDate.now());
            u.setCreatedAt(LocalDateTime.now());
            chatUsageMapper.insert(u);
        } catch (Exception e) {
            log.warn("对话上报失败：{}", e.getMessage());
        }
        return Result.success();
    }

    /** 数据洞察工作台访问上报（前端进入工作台调用，fire-and-forget，按天累计） */
    @PostMapping("/track-view")
    @Operation(summary = "上报一次数据洞察工作台访问（按天累计）")
    public Result<Void> trackView(@RequestBody(required = false) Map<String, Object> body) {
        try {
            if (body == null || body.get("workbench") == null) return Result.success();
            String wb = String.valueOf(body.get("workbench")).trim();
            if (wb.isEmpty()) return Result.success();
            if (wb.length() > 32) wb = wb.substring(0, 32);
            InsightView v = new InsightView();
            v.setWorkbench(wb);
            v.setStatDate(LocalDate.now());
            v.setCreatedAt(LocalDateTime.now());
            insightViewMapper.insert(v);
        } catch (Exception e) {
            log.warn("洞察访问上报失败：{}", e.getMessage());
        }
        return Result.success();
    }

    /** 数据洞察使用排名（后台仪表盘） */
    @GetMapping("/usage")
    @org.springframework.security.access.prepost.PreAuthorize("@authz.has('admin.dashboard')")
    @Operation(summary = "数据洞察使用统计（各工作台访问量，仅后台仪表盘）")
    public Result<Map<String, Object>> usage() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            out.put("rows", insightViewMapper.byWorkbench());
            out.put("total", insightViewMapper.total());
        } catch (Exception e) {
            log.warn("洞察使用统计失败：{}", e.getMessage());
            out.put("rows", new ArrayList<>());
            out.put("total", 0L);
        }
        return Result.success(out);
    }

    /** 首页统计总览：仅平台级脱敏聚合，供所有登录用户首页 KPI 使用，不开放洞察明细 */
    @GetMapping("/public-overview")
    @Operation(summary = "首页统计总览（公开脱敏聚合）")
    public Result<Map<String, Object>> publicOverview() {
        return Result.success(buildOverview());
    }

    /** 数据洞察总览聚合：仅授权洞察账号可访问 */
    @GetMapping("/overview")
    @Operation(summary = "洞察总览（仅授权洞察账号）")
    public Result<Map<String, Object>> overview(Authentication auth) {
        permissionService.assertPerm((Long) auth.getPrincipal(), "insight.access");
        return Result.success(buildOverview());
    }

    private Map<String, Object> buildOverview() {
        Map<String, Object> out = new LinkedHashMap<>();

        // 在校生（学籍口径）
        Map<String, Object> stu = new LinkedHashMap<>();
        try {
            Integer n = warehouseProvider.get()
                    .queryForObject("SELECT count(*) FROM usr_gxai.t_bzks WHERE sfzx='01' AND dke_op_type <> 'd'", Integer.class);
            stu.put("count", n);
            stu.put("asOf", LocalDate.now().toString());
        } catch (Exception e) {
            log.warn("在校生统计失败：{}", e.getMessage());
            stu.put("count", null);
        }
        out.put("students", stu);

        // 近 7 天对话（按天补零）
        List<Map<String, Object>> chat7d = new ArrayList<>();
        try {
            LocalDate from = LocalDate.now().minusDays(6);
            Map<String, Integer> map = new HashMap<>();
            for (Map<String, Object> r : chatUsageMapper.chatByDay(from)) {
                map.put(String.valueOf(r.get("d")).substring(0, 10), ((Number) r.get("n")).intValue());
            }
            for (int i = 6; i >= 0; i--) {
                LocalDate d = LocalDate.now().minusDays(i);
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("d", String.format("%02d-%02d", d.getMonthValue(), d.getDayOfMonth()));
                o.put("n", map.getOrDefault(d.toString(), 0));
                chat7d.add(o);
            }
        } catch (Exception e) {
            log.warn("近7天对话统计失败：{}", e.getMessage());
        }
        out.put("chat7d", chat7d);

        // 学院活跃度（智能体访问量按学院）
        List<Map<String, Object>> colleges = new ArrayList<>();
        try {
            for (Map<String, Object> r : chatUsageMapper.collegeActivity()) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("name", r.get("name"));
                o.put("n", ((Number) r.getOrDefault("n", 0)).intValue());
                colleges.add(o);
            }
        } catch (Exception e) {
            log.warn("学院活跃度统计失败：{}", e.getMessage());
        }
        out.put("collegeActivity", colleges);

        // 场景分布（智能体访问量按分类）
        List<Map<String, Object>> scenes = new ArrayList<>();
        try {
            for (Map<String, Object> r : chatUsageMapper.sceneActivity()) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("label", r.get("label"));
                o.put("n", ((Number) r.getOrDefault("n", 0)).intValue());
                scenes.add(o);
            }
        } catch (Exception e) {
            log.warn("场景分布统计失败：{}", e.getMessage());
        }
        out.put("scenes", scenes);

        // 知识库规模（真实：kb / kb_file / kb_chunk 三表 count(*)）
        Map<String, Object> kb = new LinkedHashMap<>();
        long kbLibs = 0L, kbFiles = 0L, kbChunks = 0L;
        try {
            Long n = kbMapper.selectCount(null);
            kbLibs = n == null ? 0L : n;
        } catch (Exception e) {
            log.warn("知识库库数统计失败：{}", e.getMessage());
        }
        try {
            Long n = kbFileMapper.selectCount(null);
            kbFiles = n == null ? 0L : n;
        } catch (Exception e) {
            log.warn("知识库文件数统计失败：{}", e.getMessage());
        }
        try {
            Long n = kbChunkMapper.selectCount(null);
            kbChunks = n == null ? 0L : n;
        } catch (Exception e) {
            log.warn("知识库知识块数统计失败：{}", e.getMessage());
        }
        kb.put("libs", kbLibs);
        kb.put("files", kbFiles);
        kb.put("chunks", kbChunks);
        out.put("kb", kb);

        // MCP 工具总数（配置驱动：sys_config.stats.mcp_tools，缺省 84；锡锡导员 xixi-mcp 全校服务）
        int mcpTools = 84;
        try {
            SysConfig c = sysConfigMapper.selectOne(
                    new LambdaQueryWrapper<SysConfig>().eq(SysConfig::getConfigKey, "stats.mcp_tools"));
            if (c != null && c.getConfigValue() != null && !c.getConfigValue().trim().isEmpty()) {
                mcpTools = Integer.parseInt(c.getConfigValue().trim());
            }
        } catch (Exception e) {
            log.warn("MCP 工具数配置读取失败，使用缺省 84：{}", e.getMessage());
        }
        out.put("mcpTools", mcpTools);

        return out;
    }
}
