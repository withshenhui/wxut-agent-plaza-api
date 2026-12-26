package com.wxut.agentplaza.service.impl;

import com.wxut.agentplaza.entity.SysUserPerm;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 辅导员权限同步计划（在册补授 / 离册回收）的纯逻辑测试。
 * 数仓名册 t_xg_fdy 可能断供（活行总数为 0），此时不得回收任何历史授权。
 */
class FdyPermSyncPlanTest {

    private static SysUserPerm row(Long id, String key, String source) {
        SysUserPerm p = new SysUserPerm();
        p.setId(id);
        p.setPermKey(key);
        p.setSource(source);
        return p;
    }

    private static Set<String> set(String... s) {
        return new HashSet<>(Arrays.asList(s));
    }

    @Test
    void inRoster_withEmptyGrants_insertsNothing() {
        CollegeSyncServiceImpl.FdySyncPlan plan = CollegeSyncServiceImpl.planFdySync(
                Collections.emptyList(), true, 100L);
        assertTrue(PermissionServiceImpl.FDY_GRANTS.isEmpty());
        assertTrue(plan.insert.isEmpty());
        assertTrue(plan.revoke.isEmpty());
    }

    @Test
    void inRoster_doesNotTouchExistingGrants() {
        List<SysUserPerm> rows = new ArrayList<>();
        rows.add(row(1L, "insight.funding", "manual"));
        rows.add(row(2L, "insight.safety", "auto_fdy"));
        CollegeSyncServiceImpl.FdySyncPlan plan = CollegeSyncServiceImpl.planFdySync(rows, true, 100L);
        assertTrue(plan.insert.isEmpty());
        assertTrue(plan.revoke.isEmpty());
    }

    @Test
    void leftRoster_withHealthyRoster_revokesOnlyAutoRows() {
        List<SysUserPerm> rows = new ArrayList<>();
        rows.add(row(11L, "insight.funding", "auto_fdy"));
        rows.add(row(12L, "insight.safety", "auto_fdy"));
        rows.add(row(13L, "insight.export", "manual"));
        CollegeSyncServiceImpl.FdySyncPlan plan = CollegeSyncServiceImpl.planFdySync(rows, false, 1078L);
        assertEquals(set("11", "12"), set(plan.revoke.stream().map(String::valueOf).toArray(String[]::new)));
        assertTrue(plan.insert.isEmpty());
    }

    @Test
    void leftRoster_withRosterOutage_doesNothing() {
        List<SysUserPerm> rows = new ArrayList<>();
        rows.add(row(11L, "insight.funding", "auto_fdy"));
        CollegeSyncServiceImpl.FdySyncPlan plan = CollegeSyncServiceImpl.planFdySync(rows, false, 0L);
        assertTrue(plan.revoke.isEmpty());
        assertTrue(plan.insert.isEmpty());
    }

    @Test
    void leftRoster_withNoAutoRows_doesNothing() {
        List<SysUserPerm> rows = new ArrayList<>();
        rows.add(row(13L, "insight.export", "manual"));
        CollegeSyncServiceImpl.FdySyncPlan plan = CollegeSyncServiceImpl.planFdySync(rows, false, 1078L);
        assertTrue(plan.revoke.isEmpty());
        assertTrue(plan.insert.isEmpty());
    }
}
