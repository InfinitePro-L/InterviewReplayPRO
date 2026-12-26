package com.interviewreplay.security;

import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.config.SecurityProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * JWT 鉴权拦截器：
 * 1. 放行登录/注册与探活接口；
 * 2. 其余 /api/** 请求必须携带 Authorization: Bearer &lt;token&gt;；
 * 3. 校验通过后把 userId 写入 {@link UserContext} 与 request attribute，供业务层做数据隔离。
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    private static final Set<String> PUBLIC_PATHS = Set.of(
            "/api/v1/auth/login",
            "/api/v1/auth/register");

    private final SecurityProperties properties;
    private final JwtService jwtService;

    public AuthInterceptor(SecurityProperties properties, JwtService jwtService) {
        this.properties = properties;
        this.jwtService = jwtService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        if (!properties.isEnabled()) {
            UserContext.set(UserContext.SYSTEM_USER_ID);
            request.setAttribute("userId", UserContext.SYSTEM_USER_ID);
            return true;
        }
        String path = request.getRequestURI();
        if (isPublic(path)) {
            return true;
        }
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        JwtService.Claims claims = jwtService.parse(header.substring(7).trim());
        UserContext.set(claims.userId());
        request.setAttribute("userId", claims.userId());
        request.setAttribute("username", claims.username());
        return true;
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
    }

    private boolean isPublic(String path) {
        if (path == null) {
            return false;
        }
        if (PUBLIC_PATHS.contains(path)) {
            return true;
        }
        return path.startsWith("/actuator/") || path.startsWith("/error");
    }
}
