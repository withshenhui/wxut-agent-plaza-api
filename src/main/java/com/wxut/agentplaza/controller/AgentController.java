package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.annotation.OperationLog;
import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.dto.AgentCreateDTO;
import com.wxut.agentplaza.dto.AgentQueryDTO;
import com.wxut.agentplaza.dto.AgentReviewDTO;
import com.wxut.agentplaza.security.Authz;
import com.wxut.agentplaza.service.AgentService;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.vo.AgentDetailVO;
import com.wxut.agentplaza.vo.AgentVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import javax.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

@Tag(name = "智能体管理")
@RestController
@RequestMapping("/api/v1/agents")
@RequiredArgsConstructor
public class AgentController {

    /** 「制度建设」分类 id：待分配用户仅可见该分类智能体 */
    private static final Long PENDING_CATEGORY_ID = 8L;

    private final AgentService agentService;
    private final PermissionService permissionService;
    private final Authz authz;
    private final com.wxut.agentplaza.service.MyAgentService myAgentService;

    @GetMapping
    @Operation(summary = "搜索智能体")
    public Result<PageResult<AgentVO>> search(AgentQueryDTO dto, Authentication auth) {
        // 端点 permitAll：匿名/游客 auth 为空（或匿名 principal）→ 保持全量；
        // 已登录且「待分配」→ 仅返回「制度建设」分类
        Long userId = currentUserId(auth);
        if (userId != null && permissionService.isPending(userId)) {
            dto.setCategoryId(PENDING_CATEGORY_ID);
        }
        // 按登录身份计算开放范围可见性（由服务端覆盖，前端传入无效）
        dto.setViewerId(userId);
        dto.setViewerAdmin(isAdmin(auth));
        // 未公开（private/pending/rejected）的用户自建智能体仅管理端显式 adminView=1 且具备 admin.agent 才可见
        if (dto.getAdminView() == null || dto.getAdminView() != 1 || !authz.has("admin.agent")) {
            dto.setAdminView(null);
            dto.setPublishStatus(null);
        }
        return Result.success(agentService.search(dto));
    }

    /** 从认证上下文取用户 id：非登录态（匿名）返回 null，不破坏游客行为 */
    private Long currentUserId(Authentication auth) {
        if (auth == null) return null;
        Object principal = auth.getPrincipal();
        return principal instanceof Long ? (Long) principal : null;
    }

    private boolean isAdmin(Authentication auth) {
        if (auth == null || currentUserId(auth) == null) return false;
        return auth.getAuthorities().stream().anyMatch(g -> "ROLE_ADMIN".equals(g.getAuthority()));
    }

    @GetMapping("/recommended")
    @Operation(summary = "获取推荐智能体")
    public Result<List<AgentVO>> recommended(Authentication auth) {
        return Result.success(agentService.listRecommended(currentUserId(auth), isAdmin(auth)));
    }

    @GetMapping("/public-stats")
    @Operation(summary = "广场公开统计（智能体总数/已上线/建设中/累计访问，不受开放范围过滤影响）")
    public Result<Map<String, Object>> publicStats() {
        return Result.success(agentService.publicStats());
    }

    @GetMapping("/{id}")
    @Operation(summary = "获取智能体详情")
    public Result<AgentDetailVO> detail(@PathVariable Long id, Authentication auth) {
        return Result.success(agentService.getDetail(id, currentUserId(auth), authz.has("admin.agent")));
    }

    @PostMapping
    @Operation(summary = "创建智能体")
    @OperationLog("创建智能体")
    public Result<Void> create(@Valid @RequestBody AgentCreateDTO dto) {
        agentService.create(dto);
        return Result.success();
    }

    @PutMapping("/{id}")
    @Operation(summary = "更新智能体")
    @OperationLog("更新智能体")
    public Result<Void> update(@PathVariable Long id, @Valid @RequestBody AgentCreateDTO dto) {
        agentService.update(id, dto);
        return Result.success();
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除智能体")
    @OperationLog("删除智能体")
    public Result<Void> delete(@PathVariable Long id) {
        agentService.delete(id);
        return Result.success();
    }

    @PutMapping("/{id}/review")
    @Operation(summary = "审核用户自建智能体（通过上架/驳回）")
    @OperationLog("审核用户自建智能体")
    public Result<AgentVO> review(@PathVariable Long id, @RequestBody AgentReviewDTO dto) {
        return Result.success(myAgentService.review(id, dto));
    }
}
