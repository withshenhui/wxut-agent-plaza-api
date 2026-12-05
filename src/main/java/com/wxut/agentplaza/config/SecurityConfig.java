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
                .antMatchers("/api/v1/auth/login", "/api/v1/auth/register", "/api/v1/auth/cas-login", "/api/v1/auth/cas-login-url", "/api/v1/auth/cas-logout-url", "/api/v1/auth/wecom-login").permitAll()
                .antMatchers("/api/v1/sso/entry", "/api/v1/sso/validate").permitAll()
                .antMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/feedback").permitAll()
                .antMatchers("/feedback", "/feedback.html").permitAll()
                .antMatchers("/api/v1/feedback/list").hasRole("ADMIN")
                .antMatchers(org.springframework.http.HttpMethod.PUT, "/api/v1/feedback/*/status").hasRole("ADMIN")
                // XixiBuddy 桌面客户端账号协议（token 由控制器自校验，见 DshAccountController）
                .antMatchers("/auth-api/**", "/api/v0/**", "/dsh/**").permitAll()
                // 知识库跨服务检索（X-Kb-Token 由控制器校验）
                .antMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/kb/search").permitAll()
                .antMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/kb/public-catalog").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/agents/**").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/industry/feed", "/api/v1/industry/news/*").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/categories/**").permitAll()
                .antMatchers(HttpMethod.GET, "/api/v1/models/**").permitAll()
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
                .antMatchers(HttpMethod.POST, "/api/v1/agents").hasRole("ADMIN")
                .antMatchers(HttpMethod.PUT, "/api/v1/agents/**").hasRole("ADMIN")
                .antMatchers(HttpMethod.DELETE, "/api/v1/agents/**").hasRole("ADMIN")
                .antMatchers(HttpMethod.POST, "/api/v1/categories").hasRole("ADMIN")
                .antMatchers(HttpMethod.PUT, "/api/v1/categories/**").hasRole("ADMIN")
                .antMatchers(HttpMethod.DELETE, "/api/v1/categories/**").hasRole("ADMIN")
                .antMatchers(HttpMethod.POST, "/api/v1/models").hasRole("ADMIN")
                .antMatchers(HttpMethod.PUT, "/api/v1/models/**").hasRole("ADMIN")
                .antMatchers(HttpMethod.DELETE, "/api/v1/models/**").hasRole("ADMIN")
                .antMatchers("/api/v1/users/**").hasRole("ADMIN")
                .antMatchers("/api/v1/logs/**").hasRole("ADMIN")
                .antMatchers(HttpMethod.PUT, "/api/v1/configs/**").hasRole("ADMIN")
                .antMatchers(HttpMethod.DELETE, "/api/v1/files/**").hasRole("ADMIN")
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
