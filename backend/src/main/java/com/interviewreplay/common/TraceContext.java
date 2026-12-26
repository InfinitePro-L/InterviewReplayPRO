package com.interviewreplay.common;

import java.util.UUID;
import org.slf4j.MDC;

/**
 * 全链路 traceId 工具：HTTP 请求 → MQ 消息 → 消费线程/线程池任务 共用同一个 traceId。
 * 基于 SLF4J MDC，日志模板通过 %X{traceId} 输出，便于按一次请求/一次任务串联日志。
 */
public final class TraceContext {

    public static final String MDC_KEY = "traceId";
    public static final String HEADER = "X-Trace-Id";

    private TraceContext() {
    }

    public static String current() {
        return MDC.get(MDC_KEY);
    }

    public static String generate() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    public static void set(String traceId) {
        MDC.put(MDC_KEY, traceId);
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }

    /** 用 incoming（若合法）或新生成的 traceId 开启当前线程上下文，返回该 traceId。 */
    public static String start(String incoming) {
        String traceId = (incoming != null && !incoming.isBlank() && incoming.length() <= 64)
                ? incoming.trim()
                : generate();
        MDC.put(MDC_KEY, traceId);
        return traceId;
    }

    /** 恢复为之前的 traceId（没有则清理）。 */
    public static void restore(String previous) {
        if (previous == null) {
            MDC.remove(MDC_KEY);
        } else {
            MDC.put(MDC_KEY, previous);
        }
    }
}
