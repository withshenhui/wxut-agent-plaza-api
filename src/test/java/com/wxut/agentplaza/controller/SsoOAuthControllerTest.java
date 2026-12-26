package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.config.SsoProperties;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.service.AuthService;
import com.wxut.agentplaza.service.SsoOAuthStore;
import org.jasig.cas.client.authentication.AttributePrincipalImpl;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** OneAPI CAS OAuth 桥接端点：授权码发放、token 兑换、userinfo。 */
class SsoOAuthControllerTest {

    private static final String SECRET = "test-shared-secret";
    private static final String REDIRECT = "https://aicenter.wxut.edu.cn/oauth/wxit-cas";

    private SsoOAuthController controller(AuthService authService) {
        SsoProperties props = new SsoProperties();
        props.setSecret(SECRET);
        return new SsoOAuthController(authService, new SsoOAuthStore(), props);
    }

    private AuthService mockAuth(String username, String nickname, Integer status) {
        AuthService auth = mock(AuthService.class);
        SysUser u = new SysUser();
        u.setUsername(username);
        u.setNickname(nickname);
        u.setStatus(status);
        when(auth.findOrCreateCasUser(anyString(), anyString())).thenReturn(u);
        return auth;
    }

    private MockHttpServletRequest casRequest(String uid, String cn) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteUser(uid);
        req.setUserPrincipal(new AttributePrincipalImpl(uid, Collections.singletonMap("cn", cn)));
        return req;
    }

    private String authorizeAndGetCode(SsoOAuthController c, String state) throws Exception {
        MockHttpServletRequest req = casRequest("2023001", "张三");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        c.authorize("wxit-cas", REDIRECT, "code", state, req, resp);
        String location = resp.getRedirectedUrl();
        assertNotNull(location, "status=" + resp.getStatus() + " header=" + resp.getHeader("Location"));
        assertTrue(location.startsWith("https://aicenter.wxut.edu.cn/v2/oneapi/oauth/wxit-cas?"), location);
        assertTrue(location.contains("state=" + state), location);
        String code = null;
        for (String kv : location.substring(location.indexOf('?') + 1).split("&")) {
            if (kv.startsWith("code=")) code = kv.substring(5);
        }
        assertNotNull(code);
        return code;
    }

    private Map<String, String> form(String code) {
        Map<String, String> p = new HashMap<>();
        p.put("grant_type", "authorization_code");
        p.put("code", code);
        p.put("client_id", "wxit-cas");
        p.put("client_secret", SECRET);
        // new-api 实际发送的 redirect_uri 带 /v2/oneapi 前缀且存在双斜杠，桥接需容忍
        p.put("redirect_uri", "https://aicenter.wxut.edu.cn/v2/oneapi//oauth/wxit-cas");
        return p;
    }

    @Test
    void authorize_token_userinfo_full_flow() throws Exception {
        SsoOAuthController c = controller(mockAuth("2023001", "张三", 1));
        String code = authorizeAndGetCode(c, "flow-state-1");

        ResponseEntity<Map<String, Object>> tokenResp = c.token(form(code), null);
        assertEquals(200, tokenResp.getStatusCodeValue());
        String accessToken = (String) tokenResp.getBody().get("access_token");
        assertNotNull(accessToken);
        assertEquals("Bearer", tokenResp.getBody().get("token_type"));

        ResponseEntity<Map<String, Object>> info = c.userinfo("Bearer " + accessToken);
        assertEquals(200, info.getStatusCodeValue());
        assertEquals("2023001", info.getBody().get("sub"));
        assertEquals("2023001", info.getBody().get("username"));
        assertEquals("张三", info.getBody().get("name"));

        // 授权码一次性：重复兑换失败
        ResponseEntity<Map<String, Object>> again = c.token(form(code), null);
        assertEquals(400, again.getStatusCodeValue());
    }

    @Test
    void token_rejects_wrong_secret() throws Exception {
        SsoOAuthController c = controller(mockAuth("2023001", "张三", 1));
        String code = authorizeAndGetCode(c, "s2");
        Map<String, String> p = form(code);
        p.put("client_secret", "wrong");
        ResponseEntity<Map<String, Object>> r = c.token(p, null);
        assertEquals(401, r.getStatusCodeValue());
    }

    @Test
    void authorize_encodes_state_param_safely() throws Exception {
        SsoOAuthController c = controller(mockAuth("2023001", "张三", 1));
        MockHttpServletRequest req = casRequest("2023001", "张三");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        c.authorize("wxit-cas", REDIRECT, "code", "a b+c&d/中文", req, resp);
        String location = resp.getRedirectedUrl();
        assertNotNull(location, "status=" + resp.getStatus() + " header=" + resp.getHeader("Location"));
        assertTrue(location.contains("state=a+b%2Bc%26d%2F%E4%B8%AD%E6%96%87"), location);
    }

    @Test
    void authorize_rejects_unregistered_redirect_uri() throws Exception {
        SsoOAuthController c = controller(mockAuth("2023001", "张三", 1));
        MockHttpServletRequest req = casRequest("2023001", "张三");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        c.authorize("wxit-cas", "https://evil.example.com/oauth/wxit-cas", "code", "s", req, resp);
        assertEquals(400, resp.getStatus());
    }

    @Test
    void authorize_redirects_access_denied_for_disabled_user() throws Exception {
        AuthService auth = mock(AuthService.class);
        when(auth.findOrCreateCasUser(anyString(), anyString()))
                .thenThrow(new BusinessException("账号已被禁用"));
        SsoOAuthController c = controller(auth);
        MockHttpServletRequest req = casRequest("2023001", "张三");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        c.authorize("wxit-cas", REDIRECT, "code", "s", req, resp);
        String location = resp.getRedirectedUrl();
        assertNotNull(location);
        assertTrue(location.contains("error=access_denied"), location);
        assertTrue(location.startsWith("https://aicenter.wxut.edu.cn/v2/oneapi/oauth/wxit-cas"), location);
    }

    @Test
    void userinfo_rejects_bad_token() {
        SsoOAuthController c = controller(mockAuth("2023001", "张三", 1));
        ResponseEntity<Map<String, Object>> r = c.userinfo("Bearer nope");
        assertEquals(401, r.getStatusCodeValue());
    }
}
