package com.interviewreplay.config;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 读缓存配置（Cache-Aside）。
 */
@Getter
@Setter
@ConfigurationProperties("interview-replay.cache")
public class CacheProperties {
    /** 总开关；false 时所有读写直接走数据库 */
    private boolean enabled = true;
    /** 正常数据的缓存时长 */
    private Duration ttl = Duration.ofMinutes(30);
    /** 空结果（防穿透占位）的缓存时长 */
    private Duration nullTtl = Duration.ofMinutes(2);
    /** 正常数据 TTL 上叠加的随机抖动上限（秒），防雪崩 */
    private int jitterSeconds = 300;
    /** 互斥重建锁的租约时长（毫秒），防击穿 */
    private long lockLeaseMs = 3000;
    /** 没抢到锁时等待缓存回填的最长时间（毫秒） */
    private long lockWaitMs = 200;
}
