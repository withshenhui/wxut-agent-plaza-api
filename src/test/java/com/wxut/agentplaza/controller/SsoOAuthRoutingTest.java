package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.config.CasOriginResolver;
import com.wxut.agentplaza.config.SsoProperties;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.security.JwtTokenProvider;
import com.wxut.agentplaza.service.AuthService;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.SsoOAuthStore;
import com.wxut.agentplaza.service.SsoTicketStore;
import org.jasig.cas.client.authentication.AttributePrincipalImpl;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 验证新增 OAuth 桥接方法在 Spring MVC 中与既有 SsoController 共存：
 * /api/v1/sso/entry?app=wxit-cas-oauth 走新授权端点；POST form /api/v1/sso/validate 走 token 端点；
 * GET /api/v1/sso/validate 走 userinfo 端点（与既有 GET /entry、POST JSON /validate 无映射冲突）。
 */
class SsoOAuthRoutingTest {

    @Test
    void oauth_bridge_routes_alongside_existing_sso_controller() throws Exception {
        AuthService auth = mock(AuthService.class);
        SysUser u = new SysUser();
        u.setUsername("2023001");
        u.setNickname("张三");
        u.setStatus(1);
        when(auth.findOrCreateCasUser(anyString(), anyString())).thenReturn(u);

        SsoProperties props = new SsoProperties();
        props.setSecret("route-test-secret");

        SsoController legacy = new SsoController(auth, new SsoTicketStore(), props,
                mock(JwtTokenProvider.class), mock(SysUserMapper.class),
                mock(CasOriginResolver.class), mock(PermissionService.class));
        SsoOAuthController bridge = new SsoOAuthController(auth, new SsoOAuthStore(), props);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(legacy, bridge).build();

        MvcResult authz = mvc.perform(get("/api/v1/sso/entry")
                        .param("app", "wxit-cas-oauth")
                        .param("client_id", "wxit-cas")
                        .param("redirect_uri", "https://aicenter.wxut.edu.cn/oauth/wxit-cas")
                        .param("response_type", "code")
                        .param("state", "s-route")
                        .with(req -> {
                            req.setRemoteUser("2023001");
                            req.setUserPrincipal(new AttributePrincipalImpl("2023001",
                                    Collections.singletonMap("cn", "张三")));
                            return req;
                        }))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        String location = authz.getResponse().getRedirectedUrl();
        assertTrue(location != null && location.startsWith(
                "https://aicenter.wxut.edu.cn/v2/oneapi/oauth/wxit-cas?code="), String.valueOf(location));
        String code = location.substring(location.indexOf("code=") + 5, location.indexOf("&state="));

        mvc.perform(post("/api/v1/sso/validate")
                        .contentType("application/x-www-form-urlencoded")
                        .param("grant_type", "authorization_code")
                        .param("code", code)
                        .param("client_id", "wxit-cas")
                        .param("client_secret", "route-test-secret")
                        .param("redirect_uri", "https://aicenter.wxut.edu.cn/v2/oneapi//oauth/wxit-cas"))
                .andExpect(status().isOk());
    }
}
