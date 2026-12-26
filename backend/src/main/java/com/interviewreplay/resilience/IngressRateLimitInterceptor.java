package com.interviewreplay.resilience;

import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.config.AnalysisRateLimitProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Spring MVC interceptor enforcing single-user ingress rate limiting on endpoints
 * annotated with {@link IngressRateLimit}.
 */
@Component
public class IngressRateLimitInterceptor implements HandlerInterceptor {

    private static final String DEFAULT_USER_ID = "1";

    private final TokenBucketRateLimiter rateLimiter;
    private final AnalysisRateLimitProperties properties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.interviewreplay.config.PipelineMetrics metrics;

    public IngressRateLimitInterceptor(
            TokenBucketRateLimiter rateLimiter,
            AnalysisRateLimitProperties properties) {
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!properties.isEnabled() || !(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        IngressRateLimit annotation = handlerMethod.getMethodAnnotation(IngressRateLimit.class);
        if (annotation == null) {
            return true;
        }
        AnalysisRateLimitProperties.Ingress ingress = properties.getIngress();
        String userId = resolveUserId(request);
        String key;
        double capacity;
        double refillRate;
        if (annotation.bucket() == IngressRateLimit.Bucket.UPLOAD_SIGN) {
            key = properties.getKeyPrefix() + ":ingress:upload:user:" + userId;
            capacity = ingress.getUploadCapacity();
            refillRate = ingress.getUploadRefillTokensPerSecond();
        } else {
            key = properties.getKeyPrefix() + ":ingress:user:" + userId;
            capacity = ingress.getCapacity();
            refillRate = ingress.getRefillTokensPerSecond();
        }
        boolean allowed = rateLimiter.tryAcquire(key, capacity, refillRate);
        if (!allowed) {
            if (metrics != null) {
                metrics.rateLimitRejected("ingress");
            }
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS);
        }
        return true;
    }

    private static String resolveUserId(HttpServletRequest request) {
        Long ctxUser = com.interviewreplay.security.UserContext.get();
        if (ctxUser != null) {
            return String.valueOf(ctxUser);
        }
        String header = request.getHeader("X-User-Id");
        if (header != null && header.matches("\\d{1,19}")) {
            return header;
        }
        return DEFAULT_USER_ID;
    }
}
