package com.wxut.agentplaza.service;

import com.wxut.agentplaza.entity.SysLoginLog;
import com.wxut.agentplaza.mapper.SysLoginLogMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import javax.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;

/** 登录审计落库（失败静默，绝不影响登录主流程）。 */
@Service
@RequiredArgsConstructor
public class LoginLogService {

    private final SysLoginLogMapper mapper;

    public void record(String username, String nickname, String method, boolean ok, String msg, HttpServletRequest req) {
        try {
            SysLoginLog l = new SysLoginLog();
            l.setUsername(cut(username, 64));
            l.setNickname(cut(nickname, 64));
            l.setMethod(method);
            l.setSuccess(ok ? 1 : 0);
            l.setMsg(cut(msg, 160));
            if (req != null) {
                l.setIp(cut(clientIp(req), 64));
                l.setUa(cut(req.getHeader("User-Agent"), 255));
            }
            l.setCreateTime(LocalDateTime.now());
            mapper.insert(l);
        } catch (Exception ignore) {
            // 审计失败不影响登录
        }
    }

    private static String cut(String s, int n) {
        if (s == null) return null;
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static String clientIp(HttpServletRequest r) {
        String x = r.getHeader("X-Forwarded-For");
        if (x != null && !x.isEmpty()) return x.split(",")[0].trim();
        String xr = r.getHeader("X-Real-IP");
        if (xr != null && !xr.isEmpty()) return xr;
        return r.getRemoteAddr();
    }
}
