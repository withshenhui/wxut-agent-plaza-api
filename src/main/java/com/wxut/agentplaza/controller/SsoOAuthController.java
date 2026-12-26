package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.exception.BusinessException;
import com.wxut.agentplaza.config.SsoProperties;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.service.AuthService;
import com.wxut.agentplaza.service.SsoOAuthStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jasig.cas.client.authentication.AttributePrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * OneAPI（new-api）自定义 OAuth Provider 的 CAS 桥接端点。
 *
 * 链路：
 *  1) 浏览器 GET  /api/v1/sso/entry?app=wxit-cas-oauth&client_id&redirect_uri&state
 *     （CAS 过滤器保护，与现有 /sso/entry 同一组过滤器）→ 校验后 302 回
 *     /v2/oneapi/oauth/wxit-cas?code=...&state=...
 *  2) new-api 后端 POST /api/v1/sso/validate (form-urlencoded) 用授权码换 access_token
 *  3) new-api 后端 GET  /api/v1/sso/validate (Bearer) 取用户信息
 *
 * 为避免改动共享的 SecurityConfig（/api/v1/sso/entry 与 /validate 已在 permitAll 白名单、
 * /entry 已挂 CAS 三件套过滤器），本控制器复用这两个既有路径：
 *  - GET  /entry 带 params=app=wxit-cas-oauth 覆盖既有 entry（Spring 精确参数映射优先）
 *  - POST /validate 以 consumes=form-urlencoded 与既有 JSON validate 区分
 *  - GET  /validate 取 userinfo
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class SsoOAuthController {

    /** 与 new-api custom_oauth_provider 中 client_id 保持一致 */
    static final String CLIENT_ID = "wxit-cas";
    /** new-api 前端 OAuth 回调 SPA 路由（站点根 /oauth/{slug}，实际 SPA 挂在 /v2/oneapi 下） */
    private static final Pattern ALLOWED_REDIRECT_PATH =
            Pattern.compile("^/(?:v2/oneapi/)?oauth/[A-Za-z0-9_-]+$");

    private final AuthService authService;
    private final SsoOAuthStore store;
    private final SsoProperties ssoProperties;

    /**
     * OAuth 授权端点（CAS 保护）。授权码由 AI 中台签发，CAS 身份与 AI 中台账号体系对齐（含禁用检查）。
     */
    @GetMapping(value = "/api/v1/sso/entry", params = "app=wxit-cas-oauth")
    public void authorize(@RequestParam(name = "client_id", required = false) String clientId,
                          @RequestParam(name = "redirect_uri", required = false) String redirectUri,
                          @RequestParam(name = "response_type", required = false) String responseType,
                          @RequestParam(name = "state", required = false) String state,
                          HttpServletRequest request,
                          HttpServletResponse response) throws IOException {
        if (!CLIENT_ID.equals(clientId)) {
            response.sendError(400, "invalid client_id");
            return;
        }
        if (!isAllowedRedirect(redirectUri)) {
            response.sendError(400, "invalid redirect_uri");
            return;
        }
        if (responseType != null && !responseType.isEmpty() && !"code".equals(responseType)) {
            response.sendError(400, "unsupported response_type");
            return;
        }
        String uid = request.getRemoteUser();
        if (uid == null || uid.isEmpty()) {
            response.sendError(401);
            return;
        }
        String cn = uid;
        Principal principal = request.getUserPrincipal();
        if (principal instanceof AttributePrincipal) {
            Object cnAttr = ((AttributePrincipal) principal).getAttributes().get("cn");
            if (cnAttr != null && !cnAttr.toString().isEmpty()) {
                cn = cnAttr.toString();
            }
        }

        try {
            SysUser user = authService.findOrCreateCasUser(uid, cn);
            if (user.getStatus() != null && user.getStatus() == 0) {
                redirectError(response, redirectUri, state, "access_denied");
                return;
            }
            String code = store.createCode(user.getUsername(), user.getNickname(), clientId);
            StringBuilder url = new StringBuilder(browserTarget(redirectUri));
            appendParam(url, "code", code);
            if (state != null) {
                appendParam(url, "state", state);
            }
            response.sendRedirect(url.toString());
            log.info("SSO OAuth: uid={} authorization code issued", uid);
        } catch (BusinessException e) {
            String msg = e.getMessage() != null ? e.getMessage() : "";
            String error = msg.contains("禁用") ? "access_denied" : "server_error";
            log.warn("SSO OAuth: uid={} authorization failed: {}", uid, error);
            redirectError(response, redirectUri, state, error);
        }
    }

    /**
     * OAuth token 端点（new-api 后端服务端调用，client_id/client_secret 校验，常量时间比较）。
     */
    @PostMapping(value = "/api/v1/sso/validate", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Map<String, Object>> token(@RequestParam Map<String, String> params,
                                                     @RequestHeader(value = "Authorization", required = false) String authHeader) {
        String clientId = params.get("client_id");
        String clientSecret = params.get("client_secret");
        // 兼容 client_secret_basic
        if ((clientId == null || clientSecret == null) && authHeader != null && authHeader.regionMatches(true, 0, "Basic ", 0, 6)) {
            try {
                String decoded = new String(Base64.getDecoder().decode(authHeader.substring(6).trim()), StandardCharsets.UTF_8);
                int idx = decoded.indexOf(':');
                if (idx > 0) {
                    clientId = decoded.substring(0, idx);
                    clientSecret = decoded.substring(idx + 1);
                }
            } catch (IllegalArgumentException ignored) {
                // fallthrough -> unauthorized
            }
        }
        if (!CLIENT_ID.equals(clientId) || !constantTimeEquals(clientSecret, ssoProperties.getSecret())) {
            return oauthError(401, "invalid_client", "客户端认证失败");
        }
        String grantType = params.get("grant_type");
        if (grantType != null && !grantType.isEmpty() && !"authorization_code".equals(grantType)) {
            return oauthError(400, "unsupported_grant_type", "仅支持 authorization_code");
        }
        String code = params.get("code");
        SsoOAuthStore.CodeEntry entry = store.consumeCode(code, clientId);
        if (entry == null) {
            return oauthError(400, "invalid_grant", "授权码无效或已过期");
        }
        String accessToken = store.createAccessToken(entry.username, entry.name);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("access_token", accessToken);
        body.put("token_type", "Bearer");
        body.put("expires_in", 3600);
        return ResponseEntity.ok(body);
    }

    /**
     * OAuth userinfo 端点（Bearer access_token，返回 new-api generic provider 约定的字段）。
     */
    @GetMapping("/api/v1/sso/validate")
    public ResponseEntity<Map<String, Object>> userinfo(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        String token = null;
        if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            token = authHeader.substring(7).trim();
        }
        SsoOAuthStore.TokenEntry entry = store.getAccessToken(token);
        if (entry == null) {
            return oauthError(401, "invalid_token", "令牌无效或已过期");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sub", entry.username);
        body.put("username", entry.username);
        String name = (entry.name != null && !entry.name.isEmpty()) ? entry.name : entry.username;
        body.put("name", name);
        body.put("display_name", name);
        return ResponseEntity.ok(body);
    }

    private boolean isAllowedRedirect(String redirectUri) {
        if (redirectUri == null || redirectUri.isEmpty()) {
            return false;
        }
        try {
            URI uri = URI.create(redirectUri);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && "aicenter.wxut.edu.cn".equalsIgnoreCase(uri.getHost())
                    && (uri.getPort() == -1 || uri.getPort() == 443)
                    && uri.getPath() != null
                    && ALLOWED_REDIRECT_PATH.matcher(uri.getPath()).matches();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private String browserTarget(String redirectUri) {
        URI uri = URI.create(redirectUri);
        String path = uri.getPath();
        if (path != null && path.startsWith("/oauth/")) {
            path = "/v2/oneapi" + path;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("https://").append(uri.getHost()).append(path);
        if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
            sb.append('?').append(uri.getRawQuery());
        }
        return sb.toString();
    }

    private void redirectError(HttpServletResponse response, String redirectUri, String state, String error) throws IOException {
        StringBuilder url = new StringBuilder(browserTarget(redirectUri));
        appendParam(url, "error", error);
        if (state != null) {
            appendParam(url, "state", state);
        }
        response.sendRedirect(url.toString());
    }

    private void appendParam(StringBuilder url, String name, String value) throws IOException {
        url.append(url.indexOf("?") >= 0 ? '&' : '?')
                .append(name).append('=')
                // Java 8: 使用 String 重载（Charset 重载 JDK 10+ 才有）
                .append(URLEncoder.encode(value == null ? "" : value, "UTF-8"));
    }

    private boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private ResponseEntity<Map<String, Object>> oauthError(int status, String error, String description) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        body.put("error_description", description);
        return ResponseEntity.status(HttpStatus.valueOf(status)).body(body);
    }
}
