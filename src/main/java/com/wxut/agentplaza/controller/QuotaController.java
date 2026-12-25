package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.QuotaUsageMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.quota.QuotaService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对话 token 配额：前台本人额度 + 后台按人用量。
 * 权限在 SecurityConfig：/quota/me=登录用户（anyRequest 兜底）；
 * /admin/quota/usage=admin.dashboard（与用量统计页同键）；/admin/quota/usage/today=admin.user（与用户管理同键）。
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class QuotaController {

    private final QuotaService quotaService;
    private final SysUserMapper userMapper;
    private final QuotaUsageMapper quotaUsageMapper;

    @GetMapping("/quota/me")
    public Result<Map<String, Object>> me(Authentication auth) {
        Long userId = auth == null ? null : (Long) auth.getPrincipal();
        SysUser u = userId == null ? null : userMapper.selectById(userId);
        return Result.success(quotaService.me(userId, u == null ? null : u.getRole()));
    }

    @GetMapping("/admin/quota/usage")
    public Result<Map<String, Object>> usage(@RequestParam(required = false) String from,
                                             @RequestParam(required = false) String to,
                                             @RequestParam(required = false) String q,
                                             @RequestParam(required = false) String role,
                                             @RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        String toD = (to == null || to.isEmpty()) ? LocalDate.now().toString() : to;
        String fromD = (from == null || from.isEmpty()) ? LocalDate.now().minusDays(6).toString() : from;
        int p = Math.max(1, page);
        int s = Math.min(100, Math.max(1, size));
        List<Map<String, Object>> records = quotaUsageMapper.usageAgg(fromD, toD, q, role, (p - 1) * s, s);
        long total = quotaUsageMapper.usageCount(fromD, toD, q, role);
        Map<String, Object> sum = quotaUsageMapper.usageSum(fromD, toD, q, role);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("records", records);
        out.put("total", total);
        out.put("sum", sum);
        out.put("from", fromD);
        out.put("to", toD);
        return Result.success(out);
    }

    @GetMapping("/admin/quota/usage/today")
    public Result<List<Map<String, Object>>> today(@RequestParam String ids) {
        List<Long> idList = new ArrayList<Long>();
        for (String s : ids.split(",")) {
            try { idList.add(Long.parseLong(s.trim())); } catch (Exception ignore) {}
        }
        if (idList.isEmpty()) return Result.success(new ArrayList<Map<String, Object>>());
        return Result.success(quotaUsageMapper.todayByUsers(idList));
    }
}
