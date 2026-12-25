package com.wxut.agentplaza.quota;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.controller.QuotaController;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.QuotaUsageMapper;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.quota.QuotaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QuotaControllerTest {

    private QuotaService quotaService;
    private SysUserMapper userMapper;
    private QuotaUsageMapper usageMapper;
    private QuotaController controller;

    @BeforeEach
    void setUp() {
        quotaService = mock(QuotaService.class);
        userMapper = mock(SysUserMapper.class);
        usageMapper = mock(QuotaUsageMapper.class);
        controller = new QuotaController(quotaService, userMapper, usageMapper);
    }

    @Test
    void meResolvesRoleFromUser() {
        SysUser u = new SysUser();
        u.setId(11L);
        u.setRole("leader");
        when(userMapper.selectById(11L)).thenReturn(u);
        Map<String, Object> me = new LinkedHashMap<String, Object>();
        me.put("enabled", false);
        when(quotaService.me(11L, "leader")).thenReturn(me);
        Authentication auth = new UsernamePasswordAuthenticationToken(11L, null, new ArrayList<>());
        Result<Map<String, Object>> r = controller.me(auth);
        assertEquals(200, r.getCode());
        assertEquals(false, r.getData().get("enabled"));
        verify(quotaService).me(11L, "leader");
    }

    @Test
    void todayParsesIdsAndSkipsGarbage() {
        List<Map<String, Object>> rows = new ArrayList<>();
        when(usageMapper.todayByUsers(anyList())).thenReturn(rows);
        Result<List<Map<String, Object>>> r = controller.today("11, 22, abc,");
        assertEquals(200, r.getCode());
        verify(usageMapper).todayByUsers(java.util.Arrays.asList(11L, 22L));
    }

    @Test
    void todayEmptyIdsReturnsEmpty() {
        Result<List<Map<String, Object>>> r = controller.today(",,");
        assertEquals(200, r.getCode());
        assertTrue(r.getData().isEmpty());
        verifyNoInteractions(usageMapper);
    }

    @Test
    void securityMatchersCoverTrailingSlashAndKeepTodayFirst() throws Exception {
        // 锁定 SecurityConfig 中后台用量 matcher 形态：today（含尾斜杠变体）在前走 admin.user，
        // usage/** 兜底走 admin.dashboard，堵住 Spring MVC 默认 trailing-slash 路由的权限绕过。
        java.nio.file.Path cfg = java.nio.file.Paths.get(
                "src/main/java/com/wxut/agentplaza/config/SecurityConfig.java");
        String src = new String(java.nio.file.Files.readAllBytes(cfg), java.nio.charset.StandardCharsets.UTF_8);
        String todayMatcher = ".antMatchers(\"/api/v1/admin/quota/usage/today\", \"/api/v1/admin/quota/usage/today/\").access(\"@authz.has('admin.user')\")";
        String usageMatcher = ".antMatchers(\"/api/v1/admin/quota/usage/**\").access(\"@authz.has('admin.dashboard')\")";
        int todayIdx = src.indexOf(todayMatcher);
        int usageIdx = src.indexOf(usageMatcher);
        assertTrue(todayIdx >= 0, "today matcher（含尾斜杠变体，admin.user）必须存在");
        assertTrue(usageIdx >= 0, "usage/** 兜底 matcher（admin.dashboard）必须存在");
        assertTrue(todayIdx < usageIdx, "today matcher 必须在 usage/** 之前，避免被兜底吞掉");
        assertTrue(src.indexOf(".anyRequest()") > usageIdx, "两条 matcher 必须在 anyRequest 之前");
        // AntPathMatcher 语义核实：/usage/** 覆盖 /usage 本身与尾斜杠/子路径；today 两变体不被吞（顺序在前）。
        org.springframework.util.AntPathMatcher m = new org.springframework.util.AntPathMatcher();
        assertTrue(m.match("/api/v1/admin/quota/usage/**", "/api/v1/admin/quota/usage"));
        assertTrue(m.match("/api/v1/admin/quota/usage/**", "/api/v1/admin/quota/usage/"));
        assertTrue(m.match("/api/v1/admin/quota/usage/today", "/api/v1/admin/quota/usage/today"));
        assertTrue(m.match("/api/v1/admin/quota/usage/today/", "/api/v1/admin/quota/usage/today/"));
    }

    @Test
    void usageDefaultsToLast7DaysAndClampsSize() {
        when(usageMapper.usageAgg(anyString(), anyString(), any(), any(), anyInt(), anyInt())).thenReturn(new ArrayList<>());
        when(usageMapper.usageCount(anyString(), anyString(), any(), any())).thenReturn(0L);
        when(usageMapper.usageSum(anyString(), anyString(), any(), any())).thenReturn(new LinkedHashMap<>());
        Result<Map<String, Object>> r = controller.usage(null, null, null, null, 1, 9999);
        assertEquals(200, r.getCode());
        String to = java.time.LocalDate.now().toString();
        String from = java.time.LocalDate.now().minusDays(6).toString();
        assertEquals(from, r.getData().get("from"));
        assertEquals(to, r.getData().get("to"));
        verify(usageMapper).usageAgg(from, to, null, null, 0, 100);
    }
}
