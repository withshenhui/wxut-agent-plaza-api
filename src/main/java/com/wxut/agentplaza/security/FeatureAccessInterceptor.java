package com.wxut.agentplaza.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wxut.agentplaza.model.FeatureDef;
import com.wxut.agentplaza.service.FeatureService;
import com.wxut.agentplaza.service.PermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class FeatureAccessInterceptor implements HandlerInterceptor {

    private static final ObjectMapper OM = new ObjectMapper();
    private final FeatureService featureService;
    private final PermissionService permissionService;

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws Exception {
        // 以 servletPath 匹配注册表 api 前缀（WAR 部署时 requestURI 含 /agent-plaza 上下文路径，直接匹配会全部漏过）
        String path = req.getServletPath();
        if (path == null || path.isEmpty()) {
            path = req.getRequestURI();
            String ctx = req.getContextPath();
            if (ctx != null && !ctx.isEmpty() && path != null && path.startsWith(ctx)) path = path.substring(ctx.length());
        }
        FeatureDef f = featureService.featureOfPath(path);
        if (f == null) return true;                 // 未注册路径 → 放行（既有 SecurityConfig 仍兜底）
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean loggedIn = auth != null && auth.isAuthenticated()
                && !(auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken);
        // 管理员保留后端全量访问权：功能 api 前缀同时承载前台读取与后台写入，
        // 若因停用某功能（如 models/plaza）而 403 掉后台 CRUD 会把管理面自己锁死。
        // 管理员放行；前台 UI 仍由注册表 gate 控制。
        if (loggedIn && isAdmin(auth)) return true;
        if (!f.isEnabled()) return deny(res, 403, "该功能暂未开放");
        if ("login".equals(f.getGate()) && !loggedIn) return deny(res, 401, "请先登录");
        if ("perm".equals(f.getGate()) || "login".equals(f.getGate())) {
            // gate=login 的 permKey 也生效（如 chat.college / industry.view）：
            // 若配置了权限点则登录后仍需具备任一权限点；未配置权限点时保持“登录即可”。
            List<String> keys = new java.util.ArrayList<>();
            if (f.getPermKey() != null && !f.getPermKey().isEmpty()) keys.add(f.getPermKey());
            if (f.getAnyPerms() != null) {
                for (String k : f.getAnyPerms()) if (k != null && !k.isEmpty() && !keys.contains(k)) keys.add(k);
            }
            if (!keys.isEmpty()) {
                if (!loggedIn) return deny(res, 401, "请先登录");
                Long uid = (Long) auth.getPrincipal();
                boolean allowed = keys.stream().anyMatch(k -> permissionService.has(uid, k));
                if (!allowed) return deny(res, 403, "无权使用该功能，如需开通请联系管理员");
            }
        }
        return true;
    }

    private boolean isAdmin(Authentication auth) {
        return auth.getAuthorities() != null && auth.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    private boolean deny(HttpServletResponse res, int code, String msg) throws Exception {
        res.setStatus(code);
        res.setContentType("application/json;charset=UTF-8");
        Map<String, Object> body = new HashMap<>();
        body.put("code", code); body.put("msg", msg);
        res.getWriter().write(OM.writeValueAsString(body));
        return false;
    }
}
