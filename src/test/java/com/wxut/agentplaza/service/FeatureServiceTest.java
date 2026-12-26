package com.wxut.agentplaza.service;

import com.wxut.agentplaza.service.impl.FeatureServiceImpl;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FeatureServiceTest {

    private FeatureServiceImpl svc() { // 无配置 → 用内置默认
        return new FeatureServiceImpl(null);
    }

    @Test
    void defaults_user_matches_legacy() {
        Set<String> expect = new HashSet<>(Arrays.asList(
            "plaza.view","chat.college","industry.view","teacher.form","kb.use","agent.create"));
        assertEquals(expect, svc().defaults("user"));
    }

    @Test
    void defaults_admin_matches_legacy() {
        Set<String> expect = new HashSet<>(Arrays.asList(
            "plaza.view","chat.college","chat.all","industry.view",
            "insight.access","insight.funding","insight.safety","insight.academic","insight.mental","insight.employment","insight.export",
            "teacher.form","kb.use","kb.manage","dev.entry","data.view","data.manage",
            "admin.dashboard","admin.agent","admin.model","admin.user","admin.config","admin.file","admin.log","admin.industry","admin.xixi","admin.quality","agent.create"));
        assertEquals(expect, svc().defaults("admin"));
    }

    @Test
    void defaults_college_admin_matches_legacy() {
        Set<String> expect = new HashSet<>(Arrays.asList(
            "plaza.view","chat.college","industry.view","teacher.form","kb.use","agent.create","dev.entry","data.view","data.manage",
            "admin.dashboard"));
        assertEquals(expect, svc().defaults("college_admin"));
    }

    @Test
    void defaults_leader_matches_legacy() {
        Set<String> expect = new HashSet<>(Arrays.asList(
            "plaza.view","chat.college","chat.all","industry.view",
            "insight.access","insight.funding","insight.safety","insight.academic","insight.mental","insight.employment","insight.export",
            "teacher.form","kb.use","agent.create","dev.entry","data.view","data.manage"));
        assertEquals(expect, svc().defaults("leader"));
    }

    @Test
    void grantable_includes_application_and_admin_perms() {
        Set<String> expect = new HashSet<>(Arrays.asList(
            "dev.entry", "kb.use", "kb.manage", "data.view", "data.manage",
            "insight.access", "insight.funding", "insight.safety", "insight.academic", "insight.mental", "insight.employment", "insight.export",
            "admin.dashboard", "admin.agent", "admin.model", "admin.user",
            "admin.config", "admin.file", "admin.log", "admin.industry", "admin.xixi", "admin.quality", "agent.create"));
        assertEquals(expect, svc().grantablePerms());
    }

    @Test
    void featureOfPath_matches_prefix() {
        assertEquals("insight", svc().featureOfPath("/api/v1/insight/funding/list").getKey());
        assertNull(svc().featureOfPath("/api/v1/auth/login"));
    }
}
