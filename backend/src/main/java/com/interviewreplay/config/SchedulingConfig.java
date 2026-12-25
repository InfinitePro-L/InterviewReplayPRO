package com.interviewreplay.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Decoupled scheduling configuration so scheduled maintenance, MQ compensation, and lease
 * reaping work consistently in both rocketmq and thread-pool modes, while allowing tests to
 * disable background scheduling via {@code analysis.scheduling.enabled=false}.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(
        prefix = "analysis.scheduling",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class SchedulingConfig {

    @Bean
    public TaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("analysis-scheduler-");
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}
