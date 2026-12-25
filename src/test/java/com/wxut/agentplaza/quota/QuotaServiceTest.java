package com.wxut.agentplaza.quota;

import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.exception.QuotaExceededException;
import com.wxut.agentplaza.mapper.QuotaUsageMapper;
import com.wxut.agentplaza.service.SysConfigService;
import com.wxut.agentplaza.service.quota.QuotaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QuotaServiceTest {

    private SysConfigService configService;
    private QuotaUsageMapper usageMapper;
    private QuotaService svc;

    private static final String CFG = "{\"enabled\":true,\"daily\":{\"user\":100,\"college_admin\":1000,\"leader\":2000,\"admin\":-1},\"default\":500}";

    @BeforeEach
    void setUp() {
        configService = mock(SysConfigService.class);
        usageMapper = mock(QuotaUsageMapper.class);
        svc = new QuotaService(configService, usageMapper);
    }

    private void stubConfig(String json) {
        SysConfig c = new SysConfig();
        c.setConfigValue(json);
        when(configService.getByKey("llm.quota")).thenReturn(c);
    }

    @Test
    void missingKeyMeansDisabledAndNoBlock() {
        when(configService.getByKey("llm.quota")).thenThrow(new RuntimeException("配置项不存在"));
        assertFalse(svc.getConfig().enabled);
        when(usageMapper.todayTotal(11L)).thenReturn(999999L);
        assertDoesNotThrow(() -> svc.assertNotExhausted(11L, "user"));
    }

    @Test
    void brokenJsonMeansDisabled() {
        stubConfig("not-json");
        assertFalse(svc.getConfig().enabled);
    }

    @Test
    void exhaustedThrowsForRole() {
        stubConfig(CFG);
        when(usageMapper.todayTotal(11L)).thenReturn(100L);
        QuotaExceededException e = assertThrows(QuotaExceededException.class, () -> svc.assertNotExhausted(11L, "user"));
        assertTrue(e.getMessage().contains("明日 0 点恢复"));
        assertTrue(QuotaExceededException.sseData().contains("\"code\":\"quota_exceeded\""));
    }

    @Test
    void belowLimitPasses() {
        stubConfig(CFG);
        when(usageMapper.todayTotal(11L)).thenReturn(99L);
        assertDoesNotThrow(() -> svc.assertNotExhausted(11L, "user"));
    }

    @Test
    void adminUnlimited() {
        stubConfig(CFG);
        when(usageMapper.todayTotal(1L)).thenReturn(99999999L);
        assertDoesNotThrow(() -> svc.assertNotExhausted(1L, "admin"));
        assertEquals(-1, svc.limitFor("admin"));
    }

    @Test
    void unknownRoleFallsBackToDefault() {
        stubConfig(CFG);
        assertEquals(500, svc.limitFor("someone_else"));
        assertEquals(500, svc.limitFor(null));
    }

    @Test
    void disabledNeverBlocks() {
        stubConfig("{\"enabled\":false,\"daily\":{\"user\":1},\"default\":1}");
        when(usageMapper.todayTotal(11L)).thenReturn(999999L);
        assertDoesNotThrow(() -> svc.assertNotExhausted(11L, "user"));
    }

    @Test
    void nullUserSkipsCheckAndRecord() {
        assertDoesNotThrow(() -> svc.assertNotExhausted(null, "user"));
        svc.record(null, 10, 20);
        verifyNoInteractions(usageMapper);
    }

    @Test
    void checkFailOpenOnDbError() {
        stubConfig(CFG);
        when(usageMapper.todayTotal(11L)).thenThrow(new RuntimeException("db down"));
        assertDoesNotThrow(() -> svc.assertNotExhausted(11L, "user"));
    }

    @Test
    void recordSwallowsErrors() {
        when(usageMapper.upsertUsage(anyLong(), anyLong(), anyLong())).thenThrow(new RuntimeException("db down"));
        assertDoesNotThrow(() -> svc.record(11L, 10, 20));
    }

    @Test
    void recordUpserts() {
        svc.record(11L, 10, 20);
        verify(usageMapper).upsertUsage(11L, 10, 20);
    }

    @Test
    void meStructure() {
        stubConfig(CFG);
        when(usageMapper.todayTotal(11L)).thenReturn(30L);
        Map<String, Object> me = svc.me(11L, "user");
        assertEquals(true, me.get("enabled"));
        assertEquals(false, me.get("unlimited"));
        assertEquals(100L, me.get("limit"));
        assertEquals(30L, me.get("used"));
        assertEquals(70L, me.get("remaining"));
        assertNotNull(me.get("date"));
    }

    @Test
    void configCachedWithinTtl() {
        stubConfig(CFG);
        svc.getConfig();
        svc.getConfig();
        svc.limitFor("user");
        verify(configService, times(1)).getByKey("llm.quota");
    }
}
