package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.annotation.OperationLog;
import com.wxut.agentplaza.common.PageResult;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.LlmPriceModel;
import com.wxut.agentplaza.service.LlmPriceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Tag(name = "大模型价格雷达")
@RestController
@RequestMapping("/api/v1/llm-price")
@RequiredArgsConstructor
public class LlmPriceController {

    private final LlmPriceService llmPriceService;

    @GetMapping("/data")
    @Operation(summary = "雷达当前价格数据（实时读库，公开）")
    public Result<Map<String, Object>> data() {
        return Result.success(llmPriceService.data());
    }

    @GetMapping("/history")
    @Operation(summary = "雷达历史快照（趋势图，公开）")
    public Result<Map<String, Object>> history(@RequestParam(defaultValue = "90") int days) {
        return Result.success(llmPriceService.history(days));
    }

    @GetMapping("/admin/models")
    @Operation(summary = "后台价格库分页")
    public Result<PageResult<LlmPriceModel>> adminPage(@RequestParam(defaultValue = "1") int page,
                                                       @RequestParam(defaultValue = "20") int size,
                                                       @RequestParam(required = false) String keyword) {
        return Result.success(llmPriceService.adminPage(page, size, keyword));
    }

    @PutMapping("/admin/models/{id}")
    @Operation(summary = "后台改价")
    @OperationLog("价格雷达改价")
    public Result<LlmPriceModel> update(@PathVariable Long id, @RequestBody LlmPriceModel dto) {
        return Result.success(llmPriceService.update(id, dto));
    }

    @PostMapping("/admin/snapshot")
    @Operation(summary = "立即生成今日快照")
    @OperationLog("价格雷达生成快照")
    public Result<Map<String, Object>> snapshot() {
        int n = llmPriceService.snapshotToday();
        // 运行环境为 JDK8：禁用 Map.of 等 9+ API
        Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("inserted", n);
        r.put("snapshots", llmPriceService.snapshotSummary());
        return Result.success(r);
    }

    @GetMapping("/admin/snapshots")
    @Operation(summary = "快照概览")
    public Result<List<Map<String, Object>>> snapshots() {
        return Result.success(llmPriceService.snapshotSummary());
    }
}