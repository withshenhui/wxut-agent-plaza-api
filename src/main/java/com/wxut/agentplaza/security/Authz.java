package com.wxut.agentplaza.security;

import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.service.PermissionService;
import com.wxut.agentplaza.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * 方法级鉴权表达式支持（@PreAuthorize("@authz.has('admin.xxx')")）。
 * 口径：平台管理员（ROLE_ADMIN）始终放行；其余按 v2.features 权限点（角色默认 + 逐人授权）判定。
 * 与 FeatureAccessInterceptor、前端 MENU_PERM 保持同一套 admin.* 权限模型。
 */
@Component("authz")
@RequiredArgsConstructor
public class Authz {

    private final PermissionService permissionService;
    private final SysConfigService sysConfigService;

    /** 站点 Logo 等公开资源：site_logo 配置直接引用 /files/download/{id}，供前台匿名 <img> 展示。 */
    public boolean isPublicFile(Long id) {
        if (id == null) return false;
        try {
            SysConfig c = sysConfigService.getByKey("site_logo");
            String v = c == null || c.getConfigValue() == null ? "" : c.getConfigValue().trim();
            if (v.isEmpty()) return false;
            return java.util.regex.Pattern
                    .compile("(?:^|/)files/download/" + id + "(?:[?#].*)?$")
                    .matcher(v).find();
        } catch (Exception e) {
            return false;
        }
    }

    public boolean has(String permKey) {
        if (permKey == null || permKey.isEmpty()) return false;
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()
                || auth instanceof AnonymousAuthenticationToken) {
            return false;
        }
        if (auth.getAuthorities() != null) {
            for (GrantedAuthority a : auth.getAuthorities()) {
                if ("ROLE_ADMIN".equals(a.getAuthority())) return true;
            }
        }
        Object p = auth.getPrincipal();
        if (!(p instanceof Long)) return false;
        try {
            return permissionService.has((Long) p, permKey);
        } catch (Exception e) {
            return false;
        }
    }

    public boolean hasAny(String... permKeys) {
        if (permKeys == null) return false;
        for (String k : permKeys) {
            if (has(k)) return true;
        }
        return false;
    }
}
