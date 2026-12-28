package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.service.content.ContentSyncService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 内容同步（门户新闻 / 校内通知 2026 定时入库到知识助手）。
 * 权限：知识库管理 kb.manage 或系统配置 admin.config。
 */
@Tag(name = "内容同步")
@RestController
@RequestMapping("/api/v1/admin/content-sync")
@RequiredArgsConstructor
@PreAuthorize("@authz.hasAny('kb.manage','admin.config')")
public class ContentSyncController {

    private final ContentSyncService syncService;

    private Long uid(Authentication auth) {
        if (auth != null && auth.getPrincipal() instanceof Long) return (Long) auth.getPrincipal();
        return null;
    }

    @GetMapping("/status")
    @Operation(summary = "同步状态与配置")
    public Result<Map<String, Object>> status() {
        return Result.success(syncService.status());
    }

    @PostMapping("/config")
    @Operation(summary = "保存同步配置（enabled/cron/year/sources）")
    public Result<Map<String, Object>> config(@RequestBody Map<String, Object> body, Authentication auth) {
        try {
            return Result.success(syncService.updateConfig(body, uid(auth)));
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        } catch (Exception e) {
            return Result.error(500, "保存失败：" + e.getMessage());
        }
    }

    @PostMapping("/test")
    @Operation(summary = "测试数仓数据源连接与数量")
    public Result<Map<String, Object>> test() {
        return Result.success(syncService.testConnection());
    }

    @PostMapping("/preview")
    @Operation(summary = "预演：只比对不入库")
    public Result<Map<String, Object>> preview(@RequestBody(required = false) Map<String, Object> body) {
        try {
            return Result.success(syncService.runPreview(jobOf(body)));
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        } catch (Exception e) {
            return Result.error(500, "预演失败：" + e.getMessage());
        }
    }

    @PostMapping("/run")
    @Operation(summary = "立即同步（后台异步执行）")
    public Result<Map<String, Object>> run(@RequestBody(required = false) Map<String, Object> body, Authentication auth) {
        try {
            return Result.success(syncService.startAsync(jobOf(body), uid(auth)));
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        } catch (Exception e) {
            return Result.error(500, "启动失败：" + e.getMessage());
        }
    }

    @GetMapping("/docs")
    @Operation(summary = "同步台账（分页/来源/状态/关键字）")
    public Result<Map<String, Object>> docs(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size,
                                            @RequestParam(required = false) String job,
                                            @RequestParam(required = false) String state,
                                            @RequestParam(required = false) String keyword) {
        return Result.success(syncService.docs(page, size, job, state, keyword));
    }

    @GetMapping("/logs")
    @Operation(summary = "同步运行记录")
    public Result<List<Map<String, Object>>> logs() {
        return Result.success(syncService.runs());
    }

    @GetMapping("/logs/{id}")
    @Operation(summary = "运行详情（含逐条明细）")
    public Result<Map<String, Object>> logDetail(@PathVariable Long id) {
        try {
            return Result.success(syncService.runDetail(id));
        } catch (IllegalArgumentException e) {
            return Result.error(404, e.getMessage());
        }
    }

    private String jobOf(Map<String, Object> body) {
        if (body == null) return "all";
        Object v = body.get("job");
        return v == null ? "all" : String.valueOf(v);
    }
}
