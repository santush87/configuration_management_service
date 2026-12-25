package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@Component
public class LookupCache {
    private static final Logger log = LoggerFactory.getLogger(LookupCache.class);
    private static final DefaultRedisScript<String> GENERATION = new DefaultRedisScript<>("""
            redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2])
            return redis.call('GET', KEYS[1])
            """, String.class);
    private static final DefaultRedisScript<Long> FILL = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[2]) ~= ARGV[1] then return 0 end
            if redis.call('SET', KEYS[1], ARGV[2], 'NX', 'PX', ARGV[3]) then return 1 end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final String ttlMillis;
    private final MeterRegistry metrics;
    private final Object[] stripes = Stream.generate(Object::new).limit(128).toArray();
    private final ArrayBlockingQueue<LookupKey> retries = new ArrayBlockingQueue<>(1024);

    public LookupCache(StringRedisTemplate redis, JsonMapper json,
                       @Value("${spring.cache.redis.time-to-live}") Duration ttl, MeterRegistry metrics) {
        if (ttl.toMillis() < 1) {
            throw new IllegalArgumentException("The lookup TTL must be at least one millisecond");
        }
        this.redis = redis;
        this.json = json;
        this.ttlMillis = Long.toString(ttl.toMillis());
        this.metrics = metrics;
    }

    ConfigurationResponse lookup(LookupKey key, Supplier<ConfigurationResponse> load) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return load.get();
        }
        var keys = keys(key);
        // Only readers on this instance coalesce. A writer never waits for a reader.
        synchronized (stripes[Math.floorMod(key.hashCode(), stripes.length)]) {
            String generation;
            try {
                String cached = redis.opsForValue().get(keys.getFirst());
                if (cached != null) {
                    var response = json.readValue(cached, ConfigurationResponse.class);
                    metrics.counter("configuration.cache", "result", "hit").increment();
                    return response;
                }
                generation = redis.execute(GENERATION, List.of(keys.getLast()), UUID.randomUUID().toString(), ttlMillis);
            } catch (RuntimeException failure) {
                warn("read", failure);
                return load.get();
            }

            metrics.counter("configuration.cache", "result", "miss").increment();
            var response = load.get();
            try {
                redis.execute(FILL, keys, generation, json.writeValueAsString(response), ttlMillis);
            } catch (RuntimeException failure) {
                warn("write", failure);
            }
            return response;
        }
    }

    private List<String> keys(LookupKey key) {
        String name = key.redisKey();
        return List.of(name, "generation:" + name);
    }

    @TransactionalEventListener
    public void invalidate(ConfigurationChanged change) {
        evict(change.previous());
        if (!change.previous().equals(change.current())) {
            evict(change.current());
        }
    }

    private boolean evict(LookupKey key) {
        try {
            redis.delete(keys(key));
            return true;
        } catch (RuntimeException failure) {
            warn("invalidation", failure);
            if (!retries.offer(key)) {
                metrics.counter("configuration.cache.dropped").increment();
            }
            return false;
        }
    }

    @Scheduled(fixedDelayString = "2s")
    void retryInvalidations() {
        for (int i = 0; i < 32; i++) {
            var key = retries.poll();
            if (key == null || !evict(key)) {
                return;
            }
        }
    }

    private void warn(String operation, RuntimeException failure) {
        metrics.counter("configuration.redis.failures", "operation", operation).increment();
        log.warn("Redis lookup {} failed ({})", operation, failure.getClass().getSimpleName());
    }
}
