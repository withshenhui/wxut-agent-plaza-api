package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.annotation.OperationLog;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.SysFile;
import com.wxut.agentplaza.service.SysFileService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.File;

@Tag(name = "文件管理")
@RestController
@RequestMapping("/api/v1/files")
@RequiredArgsConstructor
public class SysFileController {

    private final SysFileService fileService;

    @PostMapping("/upload")
    @Operation(summary = "上传文件")
    @OperationLog("上传文件")
    @org.springframework.security.access.prepost.PreAuthorize("@authz.hasAny('admin.file','admin.config')")
    public Result<SysFile> upload(@RequestParam("file") MultipartFile file, Authentication auth) {
        Long userId = (Long) auth.getPrincipal();
        return Result.success(fileService.upload(file, userId));
    }

    @GetMapping
    @Operation(summary = "文件列表（分页）")
    @org.springframework.security.access.prepost.PreAuthorize("@authz.has('admin.file')")
    public Result<com.wxut.agentplaza.common.PageResult<SysFile>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(fileService.list(keyword, page, size));
    }

    @GetMapping("/{id}")
    @Operation(summary = "获取文件信息")
    @org.springframework.security.access.prepost.PreAuthorize("@authz.has('admin.file')")
    public Result<SysFile> getById(@PathVariable Long id) {
        SysFile f = fileService.getById(id);
        if (f == null) return Result.error(404, "文件不存在");
        return Result.success(f);
    }

    @GetMapping("/download/{id}")
    @org.springframework.security.access.prepost.PreAuthorize("@authz.hasAny('admin.file','admin.config') or @authz.isPublicFile(#id)")
    @Operation(summary = "下载文件")
    public ResponseEntity<Resource> download(@PathVariable Long id) {
        SysFile sysFile = fileService.getById(id);
        if (sysFile == null || sysFile.getFilePath() == null) return ResponseEntity.notFound().build();
        File f = new File(sysFile.getFilePath());
        if (!f.exists() || !f.isFile()) return ResponseEntity.notFound().build();
        Resource resource = new FileSystemResource(f);
        String name = sysFile.getOriginalName() == null ? "file" : sysFile.getOriginalName().replace("\"", "").replace("\r", "").replace("\n", "");
        MediaType mt;
        try {
            mt = MediaType.parseMediaType(sysFile.getMimeType() != null ? sysFile.getMimeType() : "application/octet-stream");
        } catch (Exception e) {
            mt = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(mt)
                .body(resource);
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除文件")
    @OperationLog("删除文件")
    @org.springframework.security.access.prepost.PreAuthorize("@authz.has('admin.file')")
    public Result<Void> delete(@PathVariable Long id) {
        fileService.delete(id);
        return Result.success();
    }
}
