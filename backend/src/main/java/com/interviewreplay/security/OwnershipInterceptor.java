package com.interviewreplay.security;

import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.mapper.InterviewRecordMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 资源归属校验（防越权 / IDOR）：
 * 所有 /api/v1/interviews/{id}/** 请求，从路径变量取出 interviewId，
 * 查库确认该记录属于当前登录用户，否则返回 403。
 * 记录不存在时放行，由业务层统一返回 404，避免泄露资源是否存在。
 */
@Component
public class OwnershipInterceptor implements HandlerInterceptor {

    private final InterviewRecordMapper interviewRecordMapper;

    public OwnershipInterceptor(InterviewRecordMapper interviewRecordMapper) {
        this.interviewRecordMapper = interviewRecordMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        Object attr = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (!(attr instanceof Map<?, ?> variables)) {
            return true;
        }
        Object rawId = variables.get("id");
        if (rawId == null) {
            return true;
        }
        long interviewId;
        try {
            interviewId = Long.parseLong(String.valueOf(rawId));
        } catch (NumberFormatException ex) {
            return true; // 交给 Spring 的类型转换失败处理，返回 400
        }
        InterviewRecord record = interviewRecordMapper.selectById(interviewId);
        if (record == null) {
            return true;
        }
        long currentUserId = UserContext.currentUserId();
        if (record.getUserId() != null && record.getUserId() != currentUserId) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return true;
    }
}
