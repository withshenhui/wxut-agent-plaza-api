package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.config.WarehouseJdbcProvider;
import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.service.PermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * 2026-12-15 权限审计修复：洞察聚合端点必须走学院数据范围门。
 * 漏洞：funding /overview /histogram 与 scene safety/academic/mental /overview
 * 只查功能权限（assertPerm）不查数据范围（resolveCollegeFilter），
 * scope=college 但未关联学院（cid=null/99 非学院机构）的账号可直连 API 拉全校聚合，
 * 而同页 colleges/students 已 403——口径不一致且泄露全校数据。
 * 修法：五个端点在功能门后补范围门；对合法学院用户仍返回全校基线（前端文案口径不变），
 * 仅拦截 none / 未关联学院 / 非学院机构。
 * 哨兵模式：数仓 Provider.get() 抛 REACHED_DB——拒绝路径绝不允许触达数仓。
 */
class InsightScopeGateTest {

    private static final Long UID = 11L;

    private PermissionService ps;
    private WarehouseJdbcProvider wp;
    private FundingInsightController funding;
    private SceneInsightController scene;
    private Authentication auth;

    @BeforeEach
    void setup() {
        ps = mock(PermissionService.class);
        wp = mock(WarehouseJdbcProvider.class);
        when(wp.get()).thenThrow(new RuntimeException("REACHED_DB"));
        funding = new FundingInsightController();
        ReflectionTestUtils.setField(funding, "permissionService", ps);
        ReflectionTestUtils.setField(funding, "warehouseProvider", wp);
        scene = new SceneInsightController();
        ReflectionTestUtils.setField(scene, "permissionService", ps);
        ReflectionTestUtils.setField(scene, "warehouseProvider", wp);
        auth = new UsernamePasswordAuthenticationToken(UID, null, Collections.emptyList());
    }

    /** 范围门拒绝（未关联学院）：BusinessException 403 直接抛出，且不触达数仓 */
    private void denyScope() {
        doThrow(new BusinessException(403, "账号未关联学院，无法查看学生数据"))
                .when(ps).resolveCollegeFilter(eq(UID), isNull());
    }

    private void assertDenied(Runnable call) {
        BusinessException ex = assertThrows(BusinessException.class, call::run);
        assertEquals(403, ex.getCode());
        verifyNoInteractions(wp);
    }

    /** 合法学院用户：必须先调用范围门（返回学院名），随后才允许进数仓（哨兵异常证明走到 DB 层） */
    private void assertScopeGateApplied(Runnable call) {
        when(ps.resolveCollegeFilter(eq(UID), isNull())).thenReturn("机械工程学院");
        RuntimeException ex = assertThrows(RuntimeException.class, call::run);
        assertEquals("REACHED_DB", ex.getMessage());
        verify(ps).resolveCollegeFilter(eq(UID), isNull());
    }

    @Test void fundingOverviewDeniesOutOfScope() {
        denyScope();
        assertDenied(() -> funding.overview(auth, 30));
    }

    @Test void fundingOverviewAppliesScopeGate() {
        assertScopeGateApplied(() -> funding.overview(auth, 30));
    }

    @Test void fundingHistogramDeniesOutOfScope() {
        denyScope();
        assertDenied(() -> funding.histogram(auth, 30));
    }

    @Test void fundingHistogramAppliesScopeGate() {
        assertScopeGateApplied(() -> funding.histogram(auth, 30));
    }

    @Test void safetyOverviewDeniesOutOfScope() {
        denyScope();
        assertDenied(() -> scene.safetyOverview(auth, 30));
    }

    @Test void safetyOverviewAppliesScopeGate() {
        assertScopeGateApplied(() -> scene.safetyOverview(auth, 30));
    }

    @Test void academicOverviewDeniesOutOfScope() {
        denyScope();
        assertDenied(() -> scene.academicOverview(auth));
    }

    @Test void academicOverviewAppliesScopeGate() {
        assertScopeGateApplied(() -> scene.academicOverview(auth));
    }

    @Test void mentalOverviewDeniesOutOfScope() {
        denyScope();
        assertDenied(() -> scene.mentalOverview(auth));
    }

    @Test void mentalOverviewAppliesScopeGate() {
        assertScopeGateApplied(() -> scene.mentalOverview(auth));
    }
}