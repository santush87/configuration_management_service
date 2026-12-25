package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LookupCacheTest {
    @Test
    void redisFailureFallsBackToDatabaseAndDoesNotPropagateDuringEviction() {
        var redis = mock(StringRedisTemplate.class);
        var key = new LookupKey("a", "dev", "key");
        var failure = new RedisConnectionFailureException("unavailable");
        when(redis.opsForValue()).thenThrow(failure);
        var keys = java.util.List.of(key.redisKey(), "generation:" + key.redisKey());
        when(redis.delete(keys)).thenThrow(failure).thenReturn(2L);
        var cache = new LookupCache(redis, JsonMapper.builder().build(), Duration.ofMinutes(5), new SimpleMeterRegistry());
        var value = new ConfigurationResponse(1L, "a", "dev", "key", "on", 0L, Instant.EPOCH, Instant.EPOCH);
        assertThat(cache.lookup(key, () -> value)).isEqualTo(value);
        cache.invalidate(new ConfigurationChanged(key, key));
        cache.retryInvalidations();
        org.mockito.Mockito.verify(redis, org.mockito.Mockito.times(2)).delete(keys);
    }
}
