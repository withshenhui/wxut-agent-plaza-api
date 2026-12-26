package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.dto.AgentQueryDTO;
import com.wxut.agentplaza.entity.SysCollege;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.SysCollegeMapper;
import com.wxut.agentplaza.security.JwtTokenProvider;
import com.wxut.agentplaza.service.AgentService;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.SysUserService;
import com.wxut.agentplaza.vo.AgentVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 企微仿真（档1：纯预览 + 门禁模拟，不真发数据/对话请求）。
 *
 * <p>管理员切换目标用户，预览「该用户在企微模式下能看到什么、点某个智能体会不会进」。
 * 关键：perms / scope / agents 一律按 <b>目标 userId</b> 计算，而非当前管理员——
 * 管理员本人不是 pending，若直接调 /agents 会拿到全量，无法复现待分配用户的视图。
 * 仅 ADMIN 可用（@PreAuthorize，与 /api/v1/users/** 同款权限语义）。
 */
@Tag(name = "管理后台")
@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminPreviewController {

    /** 「制度建设」分类 id：待分配用户仅可见该分类智能体（与 AgentController 口径一致） */
    private static final Long PENDING_CATEGORY_ID = 8L;

    private final SysUserService userService;
    private final PermissionService permissionService;
    private final AgentService agentService;
    private final SysConfigService sysConfigService;
    private final SysCollegeMapper collegeMapper;
    private final JwtTokenProvider jwtTokenProvider;

    /** 读取 plaza.hide_building 配置；缺失或读取异常按默认 on（隐藏建设中）处理。 */
    private String hideBuildingConfig() {
        try {
            com.wxut.agentplaza.entity.SysConfig c = sysConfigService.getByKey("plaza.hide_building");
            return c != null && c.getConfigValue() != null ? c.getConfigValue().trim() : "";
        } catch (Exception e) {
            return "";
        }
    }

    @GetMapping("/preview")
    @PreAuthorize("@authz.has('admin.user')")
    @Operation(summary = "企微仿真：预览指定用户在企微模式下的可见范围与门禁")
    public Result<Map<String, Object>> preview(@RequestParam Long userId) {
        // 找不到用户 → 业务错误（getUserById 抛 BusinessException）
        SysUser u = userService.getUserById(userId);

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", u.getId());
        user.put("username", u.getUsername());
        user.put("nickname", u.getNickname());
        user.put("role", u.getRole());
        user.put("pending", u.getPending() == null ? 0 : u.getPending());
        user.put("collegeId", u.getCollegeId());
        String collegeName = null;
        if (u.getCollegeId() != null) {
            SysCollege c = collegeMapper.selectById(u.getCollegeId());
            collegeName = c != null ? c.getName() : null;
        }
        user.put("collegeName", collegeName);

        // 权限集与数据范围：按目标用户计算（不是当前管理员）
        Set<String> perms = permissionService.perms(userId);
        Map<String, Object> scope = permissionService.scope(userId);

        // 该用户在广场会看到的智能体：复用 /agents 的 pending→category_id=8 过滤 + 现有排序
        AgentQueryDTO dto = new AgentQueryDTO();
        dto.setPage(1);
        dto.setSize(500);
        // 与前台广场同口径：plaza.hide_building 默认 on（隐藏建设中，不传 includeBuilding）；
        // 仅当后台显式配置为 off 时才包含建设中卡片（前端虚线标记/置底）
        if ("off".equalsIgnoreCase(hideBuildingConfig())) {
            dto.setIncludeBuilding(1);
        }
        dto.setViewerId(userId);
        if (permissionService.isPending(userId)) {
            dto.setCategoryId(PENDING_CATEGORY_ID);
        }
        PageResult<AgentVO> page = agentService.search(dto);

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("user", user);
        r.put("perms", new ArrayList<>(perms));
        r.put("scope", scope.get("scope"));
        r.put("agents", page.getRecords());
        return Result.success(r);
    }

    /**
     * 企微仿真：为指定用户签发一枚登录 token（等价该用户「企微免密登录」成功后的凭证）。
     * 管理后台用它在同源 iframe 中加载真实企微 H5 页面（/v2/?wecom=1&emb=1），
     * 从而 1:1 复现「该用户在企微里看到的页面」，可点击真实使用。仅 ADMIN 可调用。
     */
    @PostMapping("/simulate-login")
    @PreAuthorize("@authz.has('admin.user')")
    @Operation(summary = "企微仿真：为指定用户签发登录 token（模拟企微免密登录）")
    public Result<Map<String, Object>> simulateLogin(@RequestBody Map<String, Object> body) {
        Long userId = Long.valueOf(String.valueOf(body.get("userId")));
        SysUser u = userService.getUserById(userId);
        boolean chatAll = "all".equals(permissionService.scope(userId).get("scope"));
        String token = jwtTokenProvider.generateToken(u.getId(), u.getUsername(), u.getRole(), u.getCollegeId(), chatAll);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("token", token);
        r.put("id", u.getId());
        r.put("username", u.getUsername());
        r.put("nickname", u.getNickname());
        return Result.success(r);
    }
}
