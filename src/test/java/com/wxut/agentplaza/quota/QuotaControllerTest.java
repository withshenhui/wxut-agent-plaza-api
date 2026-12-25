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
