package com.wxut.agentplaza.config;

import com.wxut.agentplaza.security.DynamicCasAuthFilter;
import com.wxut.agentplaza.security.DynamicCasValidationFilter;
import com.wxut.agentplaza.security.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.jasig.cas.client.util.HttpServletRequestWrapperFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableGlobalMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableGlobalMethodSecurity(prePostEnabled = true)
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final CasConfig casConfig;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf().disable()
            .sessionManagement().sessionCreationPolicy(SessionCreationPolicy.STATELESS)
            .and()
            .authorizeRequests()
                .antMatchers("/api/v1/auth/login", "/api/v1/auth/cas-login", "/api/v1/auth/cas-login-url", "/api/v1/auth/cas-logout-url", "/api/v1/auth/wecom-login").permitAll()
                .antMatchers("/api/v1/sso/entry", "/api/v1/sso/validate").permitAll()
                .antMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/feedback").permitAll()
                .antMatchers("/feedback", "/feedback.html").permitAll()
                // 尾斜杠变体必须与精确路径同权限：MVC 默认 trailing-slash 路由会把 /list/、/status/
                // 也送到控制器，漏配变体即落入 anyRequest().authenticated() 形成提权（P-27）。
                .antMatchers("/api/v1/feedback/list", "/api/v1/feedback/list/").access("@authz.has('admin.dashboard')")
                .antMatchers(org.springframework.http.HttpMethod.PUT, "/api/v1/feedback/*/status", "/api/v1/feedback/*/status/").access("@authz.has('admin.dashboard')")
                // XixiBuddy 桌面客户端账号协议（token 由控制器自校验，见 DshAccountController）
                .antMatchers("/auth-api/**", "/api/v0/**", "/dsh/**").permitAll()
                // XixiBuddy 客户端对话上报（自带 x-dsh-auth-token 校验，不是 JWT）
                .antMatchers("/api/v1/xixibuddy/**").permitAll()
                // 知识库跨服务检索（X-Kb-Token 由控制器校验）
                .antMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/kb/search").permitAll()
                // 能力广场内网端点（控制器仅放行 127.0.0.1/::1；/auth/verify 校验 PAT，/audit 收审计）
                .antMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/cap/auth/verify", "/api/v1/cap/auth/verify/").permitAll()
                .antMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/cap/auth/internal/issue", "/api/v1/cap/auth/internal/issue/").permitAll()
                .antMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/cap/auth/desktop/issue", "/api/v1/cap/auth/desktop/issue/").permitAll()
                .antMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/cap/audit", "/api/v1/cap/audit/").permitAll()
                .antMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/cap/market/index", "/api/v1/cap/market/index/").permitAll()
                .antMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/kb/public-catalog").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/agents/**").permitAll()
                .antMatchers("/api/v1/my-agents/**").access("@authz.has('agent.create')")
                .antMatchers(HttpMethod.GET, "/api/v1/industry/feed", "/api/v1/industry/news/*").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/categories/**").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/models/**").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/llm-price/data", "/api/v1/llm-price/history").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/colleges/**").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/configs/*").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/configs/llm/current-model").permitAll()
                .antMatchers(HttpMethod.POST, "/api/v1/insight/track-chat").permitAll()
                .antMatchers(HttpMethod.POST, "/api/v1/insight/track-view").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/files/download/**").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/client-builds").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/client-builds/releases").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/client-builds/*/download").permitAll()
                .antMatchers("/site/**", "/xixibuddy/**").permitAll()
                .antMatchers("/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**").permitAll()
                .antMatchers("/", "/index.html", "/assets/**", "/images/**", "/*.js", "/*.css", "/*.png", "/*.svg", "/*.ico", "/*.html").permitAll()
                .antMatchers("/v2/**").permitAll()
                .antMatchers("/api/v1/insight/**").authenticated()
                .antMatchers(HttpMethod.POST, "/api/v1/agents", "/api/v1/agents/").access("@authz.has('admin.agent')")
                .antMatchers(HttpMethod.PUT, "/api/v1/agents/**").access("@authz.has('admin.agent')")
                .antMatchers(HttpMethod.DELETE, "/api/v1/agents/**").access("@authz.has('admin.agent')")
                .antMatchers(HttpMethod.POST, "/api/v1/categories", "/api/v1/categories/").access("@authz.has('admin.agent')")
                .antMatchers(HttpMethod.PUT, "/api/v1/categories/**").access("@authz.has('admin.agent')")
                .antMatchers(HttpMethod.DELETE, "/api/v1/categories/**").access("@authz.has('admin.agent')")
                .antMatchers(HttpMethod.POST, "/api/v1/models", "/api/v1/models/").access("@authz.has('admin.model')")
                .antMatchers(HttpMethod.PUT, "/api/v1/models/**").access("@authz.has('admin.model')")
                .antMatchers(HttpMethod.DELETE, "/api/v1/models/**").access("@authz.has('admin.model')")
                .antMatchers("/api/v1/llm-price/admin/**").access("@authz.has('admin.model')")
                // 本人资料/密码：任意登录用户可改自己的（必须在 /users/** 之前）
                .antMatchers(HttpMethod.PUT, "/api/v1/users/profile", "/api/v1/users/password").authenticated()
                .antMatchers("/api/v1/users/**").access("@authz.has('admin.user')")
                .antMatchers("/api/v1/logs/**").access("@authz.has('admin.log')")
                // 对话配额：按人明细（与用量统计页同键）/ 用户列表今日用量（与用户管理同键）；/quota/me 走 anyRequest 登录兜底
                // 注意：MVC 默认 trailing-slash 匹配会把 /usage/、/usage/today/ 也路由到控制器，
                // 故 today 显式含尾斜杠变体且在前，usage/** 兜底覆盖 /usage 本身与一切子路径，防权限绕过。
                .antMatchers("/api/v1/admin/quota/usage/today", "/api/v1/admin/quota/usage/today/").access("@authz.has('admin.user')")
                .antMatchers("/api/v1/admin/quota/usage/**").access("@authz.has('admin.dashboard')")
                // 配置写权限按 key 细分在 SysConfigController 内校验（admin.config，或 admin.user 管理角色默认矩阵 v2.features/rbac.data_scope）
                .antMatchers(HttpMethod.PUT, "/api/v1/configs/**").authenticated()
                .antMatchers(HttpMethod.DELETE, "/api/v1/files/**").access("@authz.has('admin.file')")
                .anyRequest().authenticated()
            .and()
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        // 防点击劫持：默认 DENY；仅当 /v2 页面以 ?emb=1 被同源 iframe 嵌入（管理后台「企微仿真」）
        // 时放开为 SAMEORIGIN，不影响其它任何响应路径。
        http.headers().frameOptions().disable();
        http.headers().addHeaderWriter((request, response) -> {
            // emb=1 是管理后台「企微仿真」专用的同源 iframe 标记（唯一），其余响应一律 DENY。
            String qs = request.getQueryString();
            boolean embed = qs != null && qs.contains("emb=1");
            response.setHeader("X-Frame-Options", embed ? "SAMEORIGIN" : "DENY");
        });
        return http.build();
    }

    @Bean
    public FilterRegistrationBean<DynamicCasAuthFilter> casAuthenticationFilter(CasOriginResolver originResolver) {
        FilterRegistrationBean<DynamicCasAuthFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new DynamicCasAuthFilter(casConfig, originResolver));
        registration.addUrlPatterns("/api/v1/auth/cas-login");
        registration.addUrlPatterns("/api/v1/sso/entry");
        registration.setOrder(1);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<DynamicCasValidationFilter> casValidationFilter(CasOriginResolver originResolver) {
        FilterRegistrationBean<DynamicCasValidationFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new DynamicCasValidationFilter(casConfig, originResolver));
        registration.addUrlPatterns("/api/v1/auth/cas-login");
        registration.addUrlPatterns("/api/v1/sso/entry");
        registration.setOrder(2);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<HttpServletRequestWrapperFilter> casWrapperFilter() {
        FilterRegistrationBean<HttpServletRequestWrapperFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new HttpServletRequestWrapperFilter());
        registration.addUrlPatterns("/api/v1/auth/cas-login");
        registration.addUrlPatterns("/api/v1/sso/entry");
        registration.setOrder(3);
        return registration;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }
}
