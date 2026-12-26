package com.interviewreplay.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.config.CacheProperties;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 面试数据读缓存（Cache-Aside 旁路缓存）。
 *
 * <ul>
 *   <li>读：先查 Redis，未命中回源数据库并回填</li>
 *   <li>防穿透：回源结果为空时写入空值占位（短 TTL）</li>
 *   <li>防击穿：回源前用 SETNX 抢互斥锁，抢不到短暂等待缓存回填</li>
 *   <li>防雪崩：正常数据 TTL 叠加随机抖动</li>
 *   <li>一致性：写操作调用 {@link #evict(String)}，事务中调用会延迟到提交后删除</li>
 *   <li>降级：Redis 不可用时直接回源数据库，不影响业务</li>
 * </ul>
 */
@Service
public class InterviewCacheService {
    private static final Logger log = LoggerFactory.getLogger(InterviewCacheService.class);
    private static final String KEY_PREFIX = "cache:interview:";
    private static final String LOCK_PREFIX = "cache:lock:";
    private static final String NULL_PLACEHOLDER = "\"__NULL__\"";
    private static final DefaultRedisScript<Long> RELEASE_LOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final CacheProperties props;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.interviewreplay.config.PipelineMetrics metrics;

    public InterviewCacheService(StringRedisTemplate redis, ObjectMapper json, CacheProperties props) {
        this.redis = redis;
        this.json = json;
        this.props = props;
    }

    private void recordAccess(String key, boolean hit) {
        if (metrics == null) {
            return;
        }
        String name = key.startsWith(KEY_PREFIX + "summary:") ? "summary"
                : key.startsWith(KEY_PREFIX + "qas:") ? "qas"
                : key.startsWith(KEY_PREFIX + "transcript:") ? "transcript" : "other";
        metrics.cacheAccess(name, hit);
    }

    public static String summaryKey(Long interviewId) {
        return KEY_PREFIX + "summary:" + interviewId;
    }

    public static String qasKey(Long interviewId) {
        return KEY_PREFIX + "qas:" + interviewId;
    }

    public static String transcriptKey(Long interviewId) {
        return KEY_PREFIX + "transcript:" + interviewId;
    }

    /**
     * 读缓存；未命中则回源并回填。
     *
     * @param isEmpty 判断回源结果是否为空（空结果会写短 TTL 占位，防穿透）
     */
    public <T> T getOrLoad(String key, TypeReference<T> type, Supplier<T> loader, Predicate<T> isEmpty) {
        if (!props.isEnabled()) {
            return loader.get();
        }
        CacheResult<T> cached;
        try {
            cached = read(key, type);
        } catch (Exception ex) {
            log.warn("cache read failed, fallback to db: key={}, reason={}", key, ex.getMessage());
            return loader.get();
        }
        if (cached.hit()) {
            recordAccess(key, true);
            return cached.value();
        }
        recordAccess(key, false);

        String lockKey = LOCK_PREFIX + key;
        String token = UUID.randomUUID().toString();
        boolean locked;
        try {
            locked = Boolean.TRUE.equals(
                    redis.opsForValue().setIfAbsent(lockKey, token, Duration.ofMillis(props.getLockLeaseMs())));
        } catch (Exception ex) {
            log.warn("cache lock failed, fallback to db: key={}, reason={}", key, ex.getMessage());
            return loader.get();
        }

        if (!locked) {
            // 没抢到锁：等一会儿再读缓存（别人正在回源），等不到就自己查库（降级）
            long deadline = System.currentTimeMillis() + Math.max(0, props.getLockWaitMs());
            while (System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                try {
                    CacheResult<T> again = read(key, type);
                    if (again.hit()) {
                        return again.value();
                    }
                } catch (Exception ignored) {
                    // 等待期间读失败，继续等或降级
                }
            }
            return loader.get();
        }

        try {
            CacheResult<T> again;
            try {
                again = read(key, type);
            } catch (Exception ex) {
                log.warn("cache re-read failed: key={}, reason={}", key, ex.getMessage());
                again = CacheResult.miss();
            }
            if (again.hit()) {
                return again.value();
            }
            T value = loader.get();
            try {
                write(key, value, isEmpty != null && isEmpty.test(value));
            } catch (Exception ex) {
                log.warn("cache write failed: key={}, reason={}", key, ex.getMessage());
            }
            return value;
        } finally {
            releaseLock(lockKey, token);
        }
    }

    /** 删除缓存；若当前在事务中，延迟到事务提交后删除（先更库，再删缓存）。 */
    public void evict(String key) {
        if (!props.isEnabled()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    doEvict(key);
                }
            });
            return;
        }
        doEvict(key);
    }

    public void evictInterview(Long interviewId) {
        evict(summaryKey(interviewId));
        evict(qasKey(interviewId));
        evict(transcriptKey(interviewId));
    }

    private void doEvict(String key) {
        try {
            redis.delete(key);
        } catch (Exception ex) {
            log.warn("cache evict failed: key={}, reason={}", key, ex.getMessage());
        }
    }

    private <T> CacheResult<T> read(String key, TypeReference<T> type) throws Exception {
        String raw = redis.opsForValue().get(key);
        if (raw == null || NULL_PLACEHOLDER.equals(raw)) {
            return CacheResult.miss();
        }
        return CacheResult.hit(json.readValue(raw, type));
    }

    private void write(String key, Object value, boolean empty) throws Exception {
        if (value == null) {
            redis.opsForValue().set(key, NULL_PLACEHOLDER, props.getNullTtl());
            return;
        }
        String payload = json.writeValueAsString(value);
        Duration ttl;
        if (empty) {
            // 空结果（如尚无摘要 / 空问答列表）缓存空对象本身 + 短 TTL：既防穿透，又保证后续读取语义正确
            ttl = props.getNullTtl();
        } else {
            int jitter = Math.max(0, props.getJitterSeconds());
            ttl = props.getTtl().plusSeconds(jitter == 0 ? 0 : ThreadLocalRandom.current().nextInt(jitter + 1));
        }
        redis.opsForValue().set(key, payload, ttl);
    }

    private void releaseLock(String lockKey, String token) {
        try {
            redis.execute(RELEASE_LOCK_SCRIPT, List.of(lockKey), token);
        } catch (Exception ex) {
            log.warn("cache unlock failed: key={}, reason={}", lockKey, ex.getMessage());
        }
    }

    private record CacheResult<T>(boolean hit, T value) {
        static <T> CacheResult<T> miss() {
            return new CacheResult<>(false, null);
        }

        static <T> CacheResult<T> hit(T value) {
            return new CacheResult<>(true, value);
        }
    }
}
