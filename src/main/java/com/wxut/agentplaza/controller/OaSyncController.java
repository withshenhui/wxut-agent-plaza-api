package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.service.oa.OaSyncService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * OA 制度文件自动同步（后台「制度同步」页）。
 * 权限：知识库管理 kb.manage 或系统配置 admin.config。响应不返回口令，仅 hasPassword。
 */
@Tag(name = "OA制度同步")
@RestController
@RequestMapping("/api/v1/admin/oa-sync")
@RequiredArgsConstructor
@PreAuthorize("@authz.hasAny('kb.manage','admin.config')")
public class OaSyncController {

    private final OaSyncService syncService;

    private Long uid(Authentication auth) {
        if (auth != null && auth.getPrincipal() instanceof Long) return (Long) auth.getPrincipal();
        return null;
    }

    @GetMapping("/status")
    @Operation(summary = "同步状态/配置（不含口令）")
    public Result<Map<String, Object>> status() {
        return Result.success(syncService.status());
    }

    @PostMapping("/config")
    @Operation(summary = "保存同步配置（enabled/cron/mode/username/password）")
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
    @Operation(summary = "测试 OA 登录与三个栏目访问")
    public Result<Map<String, Object>> test() {
        return Result.success(syncService.testConnection());
    }

    @PostMapping("/preview")
    @Operation(summary = "预演：只比对不下载不入库")
    public Result<Map<String, Object>> preview(Authentication auth) {
        try {
            return Result.success(syncService.run("preview", "preview", uid(auth)));
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        } catch (Exception e) {
            return Result.error(500, "预演失败：" + e.getMessage());
        }
    }

    @PostMapping("/run")
    @Operation(summary = "立即同步（后台异步执行）")
    public Result<Map<String, Object>> run(Authentication auth) {
        try {
            return Result.success(syncService.startAsync("manual", uid(auth)));
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        } catch (Exception e) {
            return Result.error(500, "启动失败：" + e.getMessage());
        }
    }

    @GetMapping("/docs")
    @Operation(summary = "OA 制度文档台账（分页/状态筛选/关键字）")
    public Result<Map<String, Object>> docs(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size,
                                            @RequestParam(required = false) String state,
                                            @RequestParam(required = false) String keyword) {
        return Result.success(syncService.docs(page, size, state, keyword));
    }

    @PostMapping("/docs/{id}/confirm")
    @Operation(summary = "待确认文档确认入库")
    public Result<Map<String, Object>> confirm(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body, Authentication auth) {
        try {
            Long kbId = kbIdOf(body);
            return Result.success(syncService.admitManually(id, kbId, uid(auth)));
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        } catch (Exception e) {
            return Result.error(500, "入库失败：" + e.getMessage());
        }
    }

    @PostMapping("/docs/{id}/reclassify")
    @Operation(summary = "调整分类并重新入库到目标知识库")
    public Result<Map<String, Object>> reclassify(@PathVariable Long id, @RequestBody Map<String, Object> body, Authentication auth) {
        try {
            return Result.success(syncService.admitManually(id, kbIdOf(body), uid(auth)));
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        } catch (Exception e) {
            return Result.error(500, "调整失败：" + e.getMessage());
        }
    }

    @PostMapping("/docs/{id}/ignore")
    @Operation(summary = "忽略该文档（不再提示待确认）")
    public Result<Void> ignore(@PathVariable Long id) {
        try {
            syncService.ignoreDoc(id);
            return Result.success();
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        }
    }

    @PostMapping("/docs/{id}/retry")
    @Operation(summary = "重试失败文档")
    public Result<Map<String, Object>> retry(@PathVariable Long id, Authentication auth) {
        try {
            syncService.retryDoc(id, uid(auth));
            Map<String, Object> out = new java.util.LinkedHashMap<String, Object>();
            out.put("ok", true);
            out.put("message", "已重新提交处理");
            return Result.success(out);
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return Result.error(409, e.getMessage());
        } catch (Exception e) {
            return Result.error(500, "重试失败：" + e.getMessage());
        }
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

    private Long kbIdOf(Map<String, Object> body) {
        if (body == null) throw new IllegalArgumentException("请选择目标知识库");
        Object v = body.get("kbId");
        if (v == null || String.valueOf(v).trim().isEmpty()) throw new IllegalArgumentException("请选择目标知识库");
        try {
            return Long.valueOf(String.valueOf(v).trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("目标知识库参数无效");
        }
    }
}
