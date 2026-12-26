package com.wxut.agentplaza.security;

import com.wxut.agentplaza.entity.SysConfig;
import com.wxut.agentplaza.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.*;

/**
 * 全局上传限制：读 sys_config
 *   upload_max_size  —— 单文件上限（MB，0/缺省=不限制）
 *   upload_allowed_types —— 允许的扩展名（逗号分隔，空=不限制）
 * 对全部 multipart 请求生效；客户端安装包上传（/api/v1/client-builds）豁免（允许大文件）。
 */
@Component
@RequiredArgsConstructor
public class UploadLimitInterceptor implements HandlerInterceptor {

    private final SysConfigService configService;

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws Exception {
        if (!(req instanceof MultipartHttpServletRequest)) return true;
        String path = path(req);
        if (path.startsWith("/api/v1/client-builds")) return true; // 客户端安装包豁免
        long maxMb = cfgLong("upload_max_size", 0);
        // 扩展名白名单仅对「通用文件管理」生效；数据集/知识库/表单等有各自更专业的类型校验
        boolean extOn = path.startsWith("/api/v1/files");
        Set<String> allowed = extOn ? cfgExts("upload_allowed_types") : Collections.emptySet();
        MultipartHttpServletRequest mp = (MultipartHttpServletRequest) req;
        for (List<MultipartFile> fs : mp.getMultiFileMap().values()) {
            for (MultipartFile f : fs) {
                if (f == null || f.isEmpty()) continue;
                if (maxMb > 0 && f.getSize() > maxMb * 1024L * 1024L) {
                    return deny(res, 413, "文件超过上传大小上限（" + maxMb + " MB）");
                }
                if (!allowed.isEmpty()) {
                    String name = f.getOriginalFilename() == null ? "" : f.getOriginalFilename();
                    String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
                    if (!allowed.contains(ext)) {
                        return deny(res, 400, "不允许的文件类型，允许：" + String.join(",", allowed));
                    }
                }
            }
        }
        return true;
    }

    private long cfgLong(String k, long def) {
        try {
            SysConfig c = configService.getByKey(k);
            if (c == null || c.getConfigValue() == null || c.getConfigValue().trim().isEmpty()) return def;
            return Long.parseLong(c.getConfigValue().trim());
        } catch (Exception e) { return def; }
    }

    private Set<String> cfgExts(String k) {
        Set<String> s = new LinkedHashSet<>();
        try {
            SysConfig c = configService.getByKey(k);
            if (c == null || c.getConfigValue() == null) return s;
            for (String x : c.getConfigValue().split("[,，\\s]+")) {
                x = x.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\.", "");
                if (!x.isEmpty()) s.add(x);
            }
        } catch (Exception ignore) { }
        return s;
    }

    /** 去掉上下文前缀（生产为 /agent-plaza），使豁免/白名单路径不受部署路径影响。 */
    private String path(HttpServletRequest req) {
        String uri = req.getRequestURI() == null ? "" : req.getRequestURI();
        String ctx = req.getContextPath();
        if (ctx != null && !ctx.isEmpty() && uri.startsWith(ctx)) uri = uri.substring(ctx.length());
        return uri;
    }

    private boolean deny(HttpServletResponse res, int code, String msg) throws Exception {
        res.setStatus(code);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write("{\"code\":" + code + ",\"message\":\"" + msg.replace("\"", "'") + "\",\"data\":null}");
        return false;
    }
}
