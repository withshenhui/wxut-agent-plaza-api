package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.office.OfficeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * AI 办事流：制度→办事指引→智能填报联动。
 * 任一登录用户（具备 AI 教师工作台权限 teacher.form）可用；只看/操作本人指引记录。
 */
@Tag(name = "AI 办事大厅")
@RestController
@RequestMapping("/api/v1/office")
@RequiredArgsConstructor
public class OfficeController {

    private final OfficeService officeService;
    private final PermissionService permissionService;

    private Long uid(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof Long)) throw new BusinessException(401, "请先登录");
        Long id = (Long) auth.getPrincipal();
        permissionService.assertPerm(id, "teacher.form");
        return id;
    }

    @GetMapping("/scenarios")
    @Operation(summary = "高频办理事项目录（含关联智能填报模板）")
    public Result<List<Map<String, Object>>> scenarios(Authentication auth) {
        uid(auth);
        return Result.success(officeService.scenarios());
    }

    @GetMapping("/history")
    @Operation(summary = "我的办事指引记录与统计")
    public Result<Map<String, Object>> history(Authentication auth) {
        return Result.success(officeService.history(uid(auth)));
    }

    @GetMapping("/guides/{id}")
    @Operation(summary = "办事指引详情")
    public Result<Map<String, Object>> detail(@PathVariable Long id, Authentication auth) {
        return Result.success(officeService.get(uid(auth), id));
    }

    @PostMapping("/guides")
    @Operation(summary = "生成办事指引（检索知识库 + 大模型整理）")
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body, Authentication auth) {
        String scenarioKey = body == null || body.get("scenarioKey") == null ? null : String.valueOf(body.get("scenarioKey"));
        String question = body == null || body.get("question") == null ? null : String.valueOf(body.get("question"));
        return Result.success(officeService.createGuide(uid(auth), scenarioKey, question));
    }

    @PostMapping("/guides/{id}/start")
    @Operation(summary = "标记开始办理并返回关联智能填报模板")
    public Result<Map<String, Object>> start(@PathVariable Long id, Authentication auth) {
        return Result.success(officeService.markStarted(uid(auth), id));
    }

    @PostMapping("/guides/{id}/done")
    @Operation(summary = "标记该事项办理完成")
    public Result<Map<String, Object>> done(@PathVariable Long id, Authentication auth) {
        return Result.success(officeService.markDone(uid(auth), id));
    }

    @PostMapping("/guides/{id}/feedback")
    @Operation(summary = "对办事指引回答反馈（有帮助/没帮助 + 原因说明）")
    public Result<Map<String, Object>> feedback(@PathVariable Long id, @RequestBody Map<String, Object> body, Authentication auth) {
        Integer fb = null;
        try {
            if (body != null && body.get("feedback") != null) fb = Integer.valueOf(String.valueOf(body.get("feedback")).trim());
        } catch (Exception ignore) {
            throw new BusinessException(400, "反馈类型无效");
        }
        String reason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        String note = body == null || body.get("note") == null ? null : String.valueOf(body.get("note"));
        return Result.success(officeService.submitFeedback(uid(auth), id, fb, reason, note));
    }
}
