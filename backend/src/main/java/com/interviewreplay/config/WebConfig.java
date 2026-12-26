package com.interviewreplay.config;

import com.interviewreplay.common.QaCategory;
import com.interviewreplay.resilience.IngressRateLimitInterceptor;
import com.interviewreplay.security.AuthInterceptor;
import com.interviewreplay.security.OwnershipInterceptor;
import java.util.Arrays;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.format.FormatterRegistry;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {
    private final ObjectProvider<IngressRateLimitInterceptor> ingressRateLimitInterceptorProvider;
    private final ObjectProvider<AuthInterceptor> authInterceptorProvider;
    private final ObjectProvider<OwnershipInterceptor> ownershipInterceptorProvider;
    private final String[] allowedOrigins;

    public WebConfig(
            ObjectProvider<IngressRateLimitInterceptor> ingressRateLimitInterceptorProvider,
            ObjectProvider<AuthInterceptor> authInterceptorProvider,
            ObjectProvider<OwnershipInterceptor> ownershipInterceptorProvider,
            @Value("${interview-replay.cors.allowed-origins:http://127.0.0.1:5173}") String allowedOriginsConfig) {
        this.ingressRateLimitInterceptorProvider = ingressRateLimitInterceptorProvider;
        this.authInterceptorProvider = authInterceptorProvider;
        this.ownershipInterceptorProvider = ownershipInterceptorProvider;
        this.allowedOrigins = Arrays.stream(allowedOriginsConfig.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void addFormatters(FormatterRegistry registry) {
        registry.addConverter(String.class, QaCategory.class, QaCategory::fromLabel);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 1. JWT 鉴权（最外层）
        authInterceptorProvider.ifAvailable(interceptor ->
                registry.addInterceptor(interceptor).addPathPatterns("/api/**").order(0));
        // 2. 入口令牌桶限流
        ingressRateLimitInterceptorProvider.ifAvailable(interceptor ->
                registry.addInterceptor(interceptor).addPathPatterns("/api/**").order(1));
        // 3. 资源归属校验（防越权访问他人的面试记录）
        ownershipInterceptorProvider.ifAvailable(interceptor -> registry.addInterceptor(interceptor)
                .addPathPatterns("/api/v1/interviews/{id}", "/api/v1/interviews/{id}/**")
                .order(2));
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.length > 0) {
            registry.addMapping("/api/**")
                    .allowedOrigins(allowedOrigins)
                    .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE");
        }
    }
}
