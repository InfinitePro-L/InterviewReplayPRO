package com.interviewreplay.config;

import com.interviewreplay.common.JobType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * 业务指标统一出口（Micrometer → /actuator/prometheus）。
 *
 * <ul>
 *   <li>ir.jobs.finished{job_type, outcome}：流水线任务完成数</li>
 *   <li>ir.job.duration{job_type}：任务执行耗时</li>
 *   <li>ir.cache.requests{cache, result}：缓存命中/未命中</li>
 *   <li>ir.rate_limit.rejected{scope}：限流拒绝次数</li>
 * </ul>
 */
@Component
public class PipelineMetrics {

    private final MeterRegistry registry;

    public PipelineMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void jobFinished(JobType jobType, String outcome, long durationMs) {
        String type = jobType != null ? jobType.name() : "UNKNOWN";
        Counter.builder("ir.jobs.finished")
                .description("Analysis jobs finished by outcome")
                .tag("job_type", type)
                .tag("outcome", outcome)
                .register(registry)
                .increment();
        if (durationMs >= 0) {
            Timer.builder("ir.job.duration")
                    .description("Analysis job execution duration")
                    .tag("job_type", type)
                    .register(registry)
                    .record(Duration.ofMillis(durationMs));
        }
    }

    public void cacheAccess(String cacheName, boolean hit) {
        Counter.builder("ir.cache.requests")
                .description("Interview cache access by result")
                .tag("cache", cacheName)
                .tag("result", hit ? "hit" : "miss")
                .register(registry)
                .increment();
    }

    public void rateLimitRejected(String scope) {
        Counter.builder("ir.rate_limit.rejected")
                .description("Rate limit rejections")
                .tag("scope", scope)
                .register(registry)
                .increment();
    }
}
