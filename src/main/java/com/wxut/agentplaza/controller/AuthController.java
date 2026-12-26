package com.wxut.agentplaza.controller;

import com.wxut.agentplaza.common.Result;
import com.wxut.agentplaza.dto.LoginDTO;
import com.wxut.agentplaza.dto.RegisterDTO;
import com.wxut.agentplaza.service.AuthService;
import com.wxut.agentplaza.service.LoginLogService;
import com.wxut.agentplaza.vo.LoginVO;
import com.wxut.agentplaza.vo.UserInfoVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import javax.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@Tag(name = "认证管理")
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final LoginLogService loginLogService;

    @PostMapping("/login")
    @Operation(summary = "用户登录")
    public Result<LoginVO> login(@Valid @RequestBody LoginDTO dto, javax.servlet.http.HttpServletRequest request) {
        try {
            LoginVO vo = authService.login(dto);
            loginLogService.record(dto.getUsername(), null, "account", true, "登录成功", request);
            return Result.success(vo);
        } catch (RuntimeException e) {
            loginLogService.record(dto.getUsername(), null, "account", false, e.getMessage(), request);
            throw e;
        }
    }

    @PostMapping("/register")
    @Operation(summary = "用户注册（已关闭，统一由管理员/CAS 建号）")
    public Result<LoginVO> register(@Valid @RequestBody RegisterDTO dto) {
        return Result.error(403, "自助注册已关闭，请联系信息化与数据服务中心开通账号");
    }

    @GetMapping("/info")
    @Operation(summary = "获取当前用户信息")
    public Result<UserInfoVO> info(Authentication auth) {
        Long userId = (Long) auth.getPrincipal();
        return Result.success(authService.getCurrentUser(userId));
    }
}
