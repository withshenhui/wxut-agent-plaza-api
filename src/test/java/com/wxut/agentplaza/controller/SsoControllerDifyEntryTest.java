package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.config.CasOriginResolver;
import com.wxut.agentplaza.config.SsoProperties;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.security.JwtTokenProvider;
import com.wxut.agentplaza.service.AuthService;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.SsoTicketStore;
import org.jasig.cas.client.authentication.AttributePrincipalImpl;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** app=dify：dev.entry 门禁 + 一次性 ticket 302 到 91 Dify passport（带 redirect 白名单）。 */
class SsoControllerDifyEntryTest {

    private static final String DIFY_CALLBACK =
            "https://aiagent.wxut.edu.cn/console/api/passport/sso-login";

    private MockMvc mvc(boolean hasDevEntry) {
        AuthService auth = mock(AuthService.class);
        SysUser u = new SysUser();
        u.setId(11L);
        u.setUsername("2013070823");
        u.setNickname("张小艾");
        u.setStatus(1);
        when(auth.findOrCreateCasUser(anyString(), anyString())).thenReturn(u);

        PermissionService perms = mock(PermissionService.class);
        when(perms.has(11L, "dev.entry")).thenReturn(hasDevEntry);

        SsoProperties props = new SsoProperties();
        props.setSecret("test-secret");
        props.getCallbacks().put("dify", DIFY_CALLBACK);

        SsoController c = new SsoController(auth, new SsoTicketStore(), props,
                mock(JwtTokenProvider.class), mock(SysUserMapper.class),
                mock(CasOriginResolver.class), perms);
        return MockMvcBuilders.standaloneSetup(c).build();
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder casGet(String app) {
        return get("/api/v1/sso/entry").param("app", app).with(req -> {
            req.setRemoteUser("2013070823");
            req.setUserPrincipal(new AttributePrincipalImpl("2013070823",
                    Collections.singletonMap("cn", "张小艾")));
            return req;
        });
    }

    @Test
    void dify_entry_issues_ticket_and_passes_safe_redirect() throws Exception {
        MvcResult r = mvc(true).perform(casGet("dify").param("redirect", "/datasets"))
                .andExpect(status().is3xxRedirection()).andReturn();
        String loc = r.getResponse().getRedirectedUrl();
        assertTrue(loc != null && loc.startsWith(DIFY_CALLBACK + "?ticket="), String.valueOf(loc));
        assertTrue(loc.contains("&redirect=%2Fdatasets"), loc);
    }

    @Test
    void dify_entry_drops_open_redirect() throws Exception {
        MvcResult r = mvc(true).perform(casGet("dify").param("redirect", "//evil.example"))
                .andExpect(status().is3xxRedirection()).andReturn();
        String loc = r.getResponse().getRedirectedUrl();
        assertTrue(loc != null && loc.startsWith(DIFY_CALLBACK + "?ticket="), String.valueOf(loc));
        assertFalse(loc.contains("evil.example"), loc);
    }

    @Test
    void dify_entry_denies_without_dev_entry_perm() throws Exception {
        MvcResult r = mvc(false).perform(casGet("dify")).andReturn();
        assertTrue(r.getResponse().getStatus() == 403, "status=" + r.getResponse().getStatus());
        assertTrue(r.getResponse().getErrorMessage() != null
                && r.getResponse().getErrorMessage().contains("申请开通制"), r.getResponse().getErrorMessage());
    }
}
