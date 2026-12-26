package com.wxut.agentplaza.config;

import com.wxut.agentplaza.security.FeatureAccessInterceptor;
import com.wxut.agentplaza.security.UploadLimitInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    @Value("${file.upload-dir:./uploads}")
    private String uploadDir;

    private final FeatureAccessInterceptor featureAccessInterceptor;
    private final UploadLimitInterceptor uploadLimitInterceptor;

    public WebMvcConfig(FeatureAccessInterceptor featureAccessInterceptor, UploadLimitInterceptor uploadLimitInterceptor) {
        this.featureAccessInterceptor = featureAccessInterceptor;
        this.uploadLimitInterceptor = uploadLimitInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(uploadLimitInterceptor).addPathPatterns("/api/v1/**");
        registry.addInterceptor(featureAccessInterceptor)
                .addPathPatterns("/api/v1/**")
                // /api/v1/kb/search 与 /api/v1/kb/public-catalog 是 token 网关（X-Kb-Token）校验的公开端点，
                // 供 XixiBuddy / 跨服务检索匿名调用，SecurityConfig 已 permitAll，必须保持匿名放行，
                // 不能被本拦截器的 kb 功能门（gate=login）拦下。
                // 洞察公共端点同样不在功能门内：首页聚合与对话/访问埋点对全部登录/匿名用户可用；
                // 洞察页与工作台接口仍由 insight.access / 各业务权限点严格校验。
                .excludePathPatterns("/api/v1/auth/**", "/api/v1/configs/**", "/api/v1/sso/**", "/api/v1/colleges/**",
                        "/api/v1/kb/search", "/api/v1/kb/public-catalog",
                        "/api/v1/cap/auth/**", "/api/v1/cap/audit", "/api/v1/cap/market/**",
                        // 个人接入令牌为登录用户自助能力（本人令牌查看/重置/吊销），不受管理员级 cap.access 功能门限制
                        "/api/v1/cap/token/**",
                        "/api/v1/insight/public-overview", "/api/v1/insight/track-chat", "/api/v1/insight/track-view");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/uploads/**")
                .addResourceLocations("file:" + uploadDir + "/");
    }
}
