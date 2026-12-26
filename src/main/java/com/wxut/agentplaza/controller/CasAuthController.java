package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.config.CasConfig;
import com.wxut.agentplaza.config.CasOriginResolver;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.security.JwtTokenProvider;
import com.wxut.agentplaza.service.AuthService;
import com.wxut.agentplaza.service.LoginLogService;
import lombok.RequiredArgsConstructor;
import org.jasig.cas.client.authentication.AttributePrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.security.Principal;

/**
 * CAS 登录相关 JSON/跳转端点。service 与前端回跳地址均按请求来源动态生成
 * （CasOriginResolver 白名单：域名 aicenter / IP 210.28.145.186:3001），
 * 保证"从哪个入口进、登录后仍回哪个入口"。
 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class CasAuthController {

    private final AuthService authService;
    private final JwtTokenProvider jwtTokenProvider;
    private final LoginLogService loginLogService;
    @org.springframework.beans.factory.annotation.Autowired
    private com.wxut.agentplaza.service.PermissionService permissionService;
    private final CasConfig casConfig;
    private final CasOriginResolver originResolver;

    @GetMapping("/cas-login-url")
    public Result<String> getCasLoginUrl(HttpServletRequest request) throws java.io.UnsupportedEncodingException {
        String serviceUrl = originResolver.resolveServerBase(request) + "/api/v1/auth/cas-login";
        // 前端入口路径（如 /v2/）通过 redirect 参数透传，登录后原路返回
        String redirect = sanitizeRedirect(request.getParameter("redirect"));
        if (redirect != null) {
            serviceUrl = serviceUrl + "?redirect=" + URLEncoder.encode(redirect, "UTF-8");
        }
        String casLoginUrl = casConfig.getServerLoginUrl() + "?service=" + URLEncoder.encode(serviceUrl, "UTF-8");
        return Result.success(casLoginUrl);
    }

    /**
     * 仅放行以 / 开头的站内路径（防开放重定向），解码后原样返回（编码由调用方负责）。
     */
    private String sanitizeRedirect(String redirect) {
        if (redirect == null || redirect.isEmpty() || !redirect.startsWith("/") || redirect.startsWith("//")) {
            return null;
        }
        try {
            return java.net.URLDecoder.decode(redirect, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return null;
        }
    }

    /** 从请求中取出经白名单校验的前端回跳前缀（redirect 参数指定，如 /v2 或 /agent-plaza/v2） */
    private String frontEndPrefix(HttpServletRequest request) {
        String redirect = request.getParameter("redirect");
        if (redirect != null && redirect.startsWith("/") && !redirect.startsWith("//")) {
            String cleaned = redirect.replaceAll("/+$", "");
            if (cleaned.matches("^/[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)?$")) {
                return cleaned;
            }
        }
        return "";
    }

    @GetMapping("/cas-logout-url")
    public Result<String> getCasLogoutUrl() {
        return Result.success(casConfig.getServerLogoutUrl());
    }

    @GetMapping("/cas-login")
    public void casLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "no-cache, no-store, must-revalidate");
        response.setHeader("Pragma", "no-cache");
        // 带 redirect 前缀：回跳用户真实入口（如域名 /v2/，不加 contextPath，避免变成 /agent-plaza/v2/）
        String prefix = frontEndPrefix(request);
        String frontEnd = prefix.isEmpty()
                ? originResolver.resolveFrontEndBase(request)
                : originResolver.resolveOrigin(request) + prefix;
        String uid = request.getRemoteUser();
        if (uid == null || uid.isEmpty()) {
            response.sendRedirect(frontEnd + "/#/cas-callback?error=auth_failed");
            return;
        }

        try {
            Principal principal = request.getUserPrincipal();
            String cn = uid;
            if (principal instanceof AttributePrincipal) {
                AttributePrincipal aPrincipal = (AttributePrincipal) principal;
                java.util.Map<String, Object> attrs = aPrincipal.getAttributes();
                Object cnAttr = attrs.get("cn");
                if (cnAttr != null) {
                    cn = cnAttr.toString();
                }
            }

            SysUser user = authService.findOrCreateCasUser(uid, cn);
            boolean chatAll = "all".equals(permissionService.scope(user.getId()).get("scope"));
            String token = jwtTokenProvider.generateToken(user.getId(), user.getUsername(), user.getRole(), user.getCollegeId(), chatAll);
            loginLogService.record(user.getUsername(), user.getNickname(), "cas", true, "CAS 登录成功", request);
            response.sendRedirect(frontEnd + "/#/cas-callback?token=" + token);
        } catch (Exception e) {
            String errorMsg = e.getMessage() != null ? e.getMessage() : "unknown";
            loginLogService.record(uid, null, "cas", false, errorMsg, request);
            if (errorMsg.contains("禁用")) {
                response.sendRedirect(frontEnd + "/#/cas-callback?error=user_disabled");
            } else {
                response.sendRedirect(frontEnd + "/#/cas-callback?error=auth_failed");
            }
        }
    }
}
