package com.interviewreplay.security;

/**
 * 当前请求的用户上下文（ThreadLocal）。
 * Web 请求由 {@link AuthInterceptor} 写入并在 afterCompletion 清理；
 * MQ 消费者 / 定时任务等非 Web 线程没有用户身份，回退到系统默认用户 1。
 */
public final class UserContext {

    public static final long SYSTEM_USER_ID = 1L;

    private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(Long userId) {
        CURRENT.set(userId);
    }

    public static Long get() {
        return CURRENT.get();
    }

    public static long currentUserId() {
        Long id = CURRENT.get();
        return id != null ? id : SYSTEM_USER_ID;
    }

    public static void clear() {
        CURRENT.remove();
    }
}
