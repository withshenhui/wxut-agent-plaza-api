package com.wxut.agentplaza.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.entity.SysUser;
import com.wxut.agentplaza.mapper.SysUserMapper;
import com.wxut.agentplaza.service.CapTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内网端点（供 186 nginx auth_request 与 49 mcp-public 调用）：
 * - POST /api/v1/cap/auth/verify：仅 127.0.0.1 / ::1；校验 Authorization: Bearer <PAT>，200 + X-Cap-* 头 / 401 + WWW-Authenticate
 * - POST /api/v1/cap/audit：MCP 服务异步上报调用审计；本机直接放行，49 等非本机调用须携带与 cap.internal-secret 一致的 X-Cap-Internal
 *   （未配置共享密钥时仅允许本机，跨主机审计需先配置密钥后重启）
 * 鉴权失败一律 401（不用 403）：学校前置代理会把 403 响应体替换成门户 HTML。
 */
@Tag(name = "插件广场·内网鉴权")
@RestController
@RequestMapping("/api/v1/cap")
@RequiredArgsConstructor
public class CapAuthController {

    private final CapTokenService tokenService;
    private final SysUserMapper userMapper;
    private final DshAccountController dshAccountController;

    @Value("${cap.internal-secret:}")
    private String internalSecret;

    private boolean isLoopback(HttpServletRequest request) {
        try {
            String addr = request.getRemoteAddr();
            if (!StringUtils.hasText(addr)) return false;
            return InetAddress.getByName(addr).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }

    @PostMapping("/auth/verify")
    @Operation(summary = "内网：校验 PAT 并返回 X-Cap-User / X-Cap-Token-Id / X-Cap-Scopes")
    public ResponseEntity<Map<String, Object>> verify(HttpServletRequest request) {
        if (!isLoopback(request)) {
            return unauthorized("internal only");
        }
        String auth = request.getHeader("Authorization");
        String raw = null;
        if (StringUtils.hasText(auth) && auth.startsWith("Bearer ")) raw = auth.substring(7).trim();
        Map<String, Object> v = tokenService.verify(raw);
        if (v == null) {
            return unauthorized("invalid or expired token: 请登录 AI 中台「我的接入」重新复制配置或重置令牌");
        }
        // 网关头只放 ASCII 安全值（学院中文名放响应体，避免 HTTP 头 latin-1 乱码）
        // X-Cap-Scope: all=全校数据 / college=本学院数据 / none=无学籍数据范围
        HttpHeaders h = new HttpHeaders();
        h.set("X-Cap-User", String.valueOf(v.get("userCid")));
        h.set("X-Cap-Token-Id", String.valueOf(v.get("tokenId")));
        h.set("X-Cap-Scopes", String.valueOf(v.get("scopes")));
        h.set("X-Cap-Role", String.valueOf(v.getOrDefault("role", "user")));
        h.set("X-Cap-College-Id", String.valueOf(v.getOrDefault("collegeId", -1)));
        h.set("X-Cap-College-Code", String.valueOf(v.getOrDefault("collegeCode", "")));
        h.set("X-Cap-Scope", String.valueOf(v.getOrDefault("dataScope", "none")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("tokenId", v.get("tokenId"));
        body.put("user", v.get("userCid"));
        body.put("scopes", v.get("scopes"));
        body.put("role", v.get("role"));
        body.put("collegeId", v.get("collegeId"));
        body.put("collegeCode", v.get("collegeCode"));
        body.put("collegeName", v.get("collegeName"));
        body.put("dataScope", v.get("dataScope"));
        body.put("scopeLabel", v.get("scopeLabel"));
        return new ResponseEntity<>(body, h, HttpStatus.OK);
    }

    private ResponseEntity<Map<String, Object>> unauthorized(String msg) {
        HttpHeaders h = new HttpHeaders();
        h.set(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"cap\", error=\"invalid_token\"");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error", "unauthorized");
        body.put("message", msg);
        return new ResponseEntity<>(body, h, HttpStatus.UNAUTHORIZED);
    }

    @PostMapping("/auth/internal/issue")
    @Operation(summary = "内网：为 CAS 用户幂等签发个人接入令牌（XixiBuddy 网关按用户注入，不返回给前端）")
    public ResponseEntity<Result<Map<String, Object>>> issueInternalToken(@RequestBody(required = false) Map<String, Object> body,
                                                                          HttpServletRequest request) {
        if (StringUtils.hasText(internalSecret)) {
            String got = request.getHeader("X-Cap-Internal");
            if (!internalSecret.equals(got)) {
                return new ResponseEntity<>(Result.error(401, "bad internal secret"), HttpStatus.UNAUTHORIZED);
            }
        } else if (!isLoopback(request)) {
            return new ResponseEntity<>(Result.error(403, "internal only"), HttpStatus.FORBIDDEN);
        }
        Object rawCid = body == null ? null : (body.get("userCid") != null ? body.get("userCid") : body.get("username"));
        String cid = rawCid == null ? "" : String.valueOf(rawCid).trim();
        if (!StringUtils.hasText(cid)) {
            return new ResponseEntity<>(Result.error(400, "缺少用户账号"), HttpStatus.BAD_REQUEST);
        }
        return issueForUsername(cid);
    }

    @PostMapping("/auth/desktop/issue")
    @Operation(summary = "XixiBuddy Desktop：用桌面登录态（x-dsh-auth-token）幂等获取当前用户个人接入令牌")
    public ResponseEntity<Result<Map<String, Object>>> issueDesktopToken(HttpServletRequest request) {
        String username = dshAccountController.usernameForRequest(request);
        if (!StringUtils.hasText(username)) {
            return new ResponseEntity<>(Result.error(401, "桌面端登录已失效，请重新登录"), HttpStatus.UNAUTHORIZED);
        }
        return issueForUsername(username);
    }

    private ResponseEntity<Result<Map<String, Object>>> issueForUsername(String username) {
        SysUser u = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, username).last("LIMIT 1"));
        if (u == null) {
            return new ResponseEntity<>(Result.error(404, "用户不存在或尚未登录过 AI 中台"), HttpStatus.NOT_FOUND);
        }
        if (u.getStatus() != null && u.getStatus() == 0) {
            return new ResponseEntity<>(Result.error(403, "账号已禁用"), HttpStatus.FORBIDDEN);
        }
        String display = StringUtils.hasText(u.getNickname()) ? u.getNickname() : u.getUsername();
        CapTokenService.Issued issued = tokenService.ensureToken(u.getId(), u.getUsername(), display);
        Map<String, Object> info = tokenService.currentInfo(u.getId(), u.getUsername(), display);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", issued.raw);
        out.put("tokenMasked", CapTokenService.mask(issued.raw));
        out.put("expiresAt", issued.row.getExpiresAt());
        out.put("scopes", issued.row.getScopes());
        out.put("userCid", u.getUsername());
        out.put("displayName", display);
        out.put("role", info.get("role"));
        out.put("collegeId", info.get("collegeId"));
        out.put("collegeCode", info.get("collegeCode"));
        out.put("collegeName", info.get("collegeName"));
        out.put("dataScope", info.get("dataScope"));
        out.put("scopeLabel", info.get("scopeLabel"));
        return ResponseEntity.ok(Result.success(out));
    }

    @PostMapping("/audit")
    @Operation(summary = "内网：MCP 服务上报调用审计")
    public ResponseEntity<Result<Map<String, Object>>> audit(@RequestBody(required = false) Map<String, Object> body,
                                                             HttpServletRequest request) {
        if (StringUtils.hasText(internalSecret)) {
            // 配置了共享密钥：186 本机与 49 mcp-public 实例（非本机）都必须携带正确密钥
            String got = request.getHeader("X-Cap-Internal");
            if (!internalSecret.equals(got)) {
                return new ResponseEntity<>(Result.error(401, "bad internal secret"), HttpStatus.UNAUTHORIZED);
            }
        } else if (!isLoopback(request)) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("ok", false);
            return new ResponseEntity<>(Result.error(403, "internal only"), HttpStatus.FORBIDDEN);
        }
        if (body != null) tokenService.audit(body, request.getRemoteAddr());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return ResponseEntity.ok(Result.success(out));
    }
}
