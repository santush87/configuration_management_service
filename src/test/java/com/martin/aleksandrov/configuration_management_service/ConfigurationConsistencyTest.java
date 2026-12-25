package com.martin.aleksandrov.configuration_management_service;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationRequest;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import com.martin.aleksandrov.configuration_management_service.exception.ConfigurationNotFoundException;
import com.martin.aleksandrov.configuration_management_service.exception.DuplicateConfigurationException;
import com.martin.aleksandrov.configuration_management_service.repository.ConfigurationEntryRepository;
import com.martin.aleksandrov.configuration_management_service.service.ConfigurationPublisher;
import com.martin.aleksandrov.configuration_management_service.service.ConfigurationService;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(properties = {"app.kafka.enabled=false", "spring.cache.redis.time-to-live=300s"})
class ConfigurationConsistencyTest extends DatabaseTest {
    private static final String PREFIX = "cms:lookup:v2:";
    @Autowired ConfigurationService service;
    @Autowired TransactionTemplate transactions;
    @Autowired StringRedisTemplate redisTemplate;
    @MockitoSpyBean ConfigurationEntryRepository repository;

    @Test
    void lightweightModeHasNoPublicationInfrastructure(@Autowired ApplicationContext context) {
        assertThat(context.getBeansOfType(ConfigurationPublisher.class)).isEmpty();
        assertThat(context.containsBean("publicationExecutor")).isFalse();
        assertThat(context.containsBean("configUpdatesTopic")).isFalse();
    }

    @Test
    void lightweightWritesDoNotAccumulateEvents(@Autowired org.springframework.jdbc.core.JdbcTemplate db) {
        var entry = service.create(request("light", "dev", "disabled"));
        service.delete(entry.id());
        assertThat(db.queryForObject("select count(*) from configuration_outbox", Long.class)).isZero();
        assertThat(db.queryForObject("select count(*) from flyway_schema_history where success and version in ('1','2','3','4')",
                Long.class)).isEqualTo(4);
    }

    @Test
    void renameEvictsOriginalLookupAndPreservesId() {
        var original = service.create(request("billing", "dev", "feature_x"));
        assertThat(service.getByKey("billing", "dev", "feature_x").configValue()).isEqualTo("enabled");
        assertThat(redisTemplate.hasKey(PREFIX + "billing:dev:feature_x")).isTrue();
        clearInvocations(repository);
        assertThat(service.getByKey("billing", "dev", "feature_x")).isEqualTo(original);
        verifyNoInteractions(repository);

        var updated = service.update(original.id(), request("billing", "dev", "feature_y"));
        assertThat(redisTemplate.hasKey(PREFIX + "billing:dev:feature_x")).isFalse();
        assertThatThrownBy(() -> service.getByKey("billing", "dev", "feature_x"))
                .isInstanceOf(ConfigurationNotFoundException.class);
        var renamed = service.getByKey("billing", "dev", "feature_y");
        assertThat(renamed.id()).isEqualTo(original.id());
        assertThat(renamed.configValue()).isEqualTo("enabled");
        assertThat(renamed.version()).isEqualTo(original.version() + 1);
        assertThat(renamed.createdAt()).isEqualTo(original.createdAt());
        assertThat(renamed.updatedAt()).isAfterOrEqualTo(original.updatedAt());
        assertThat(renamed).isEqualTo(updated).isEqualTo(service.getById(original.id()));
    }

    @ParameterizedTest
    @CsvSource({"move-app,other,dev", "move-env,billing,prod"})
    void movingAnEntryInvalidatesBothIdentities(String key, String app, String env) {
        var original = cached(key);
        String target = PREFIX + app + ":" + env + ":" + key;
        redisTemplate.opsForValue().set(target, "obsolete", Duration.ofMinutes(1));
        var moved = service.update(original.id(), request(app, env, key));
        assertThat(redisTemplate.hasKey(target)).isFalse();
        assertThatThrownBy(() -> service.getByKey("billing", "dev", key))
                .isInstanceOf(ConfigurationNotFoundException.class);
        assertThat(service.getByKey(app, env, key)).isEqualTo(moved);
        assertThat(moved.id()).isEqualTo(original.id());
    }

    @Test
    void valueUpdateAndDeletePreserveUnrelatedCacheEntries() {
        var original = cached("value");
        cached("unrelated");
        var updated = service.update(original.id(), new ConfigurationRequest("billing", "dev", "value", "off"));
        assertThat(service.getByKey("billing", "dev", "value").configValue()).isEqualTo("off");
        assertThat(updated.version()).isEqualTo(original.version() + 1);
        service.delete(original.id());
        assertThatThrownBy(() -> service.getByKey("billing", "dev", "value"))
                .isInstanceOf(ConfigurationNotFoundException.class);
        assertThat(redisTemplate.hasKey(PREFIX + "billing:dev:unrelated")).isTrue();
    }

    @Test
    void rollbackNeitherEvictsTheOldLookupNorCachesUncommittedData() {
        var original = cached("before");
        transactions.executeWithoutResult(status -> {
            service.update(original.id(), request("billing", "dev", "after"));
            assertThat(service.getByKey("billing", "dev", "after").id()).isEqualTo(original.id());
            assertThat(redisTemplate.hasKey(PREFIX + "billing:dev:after")).isFalse();
            assertThat(redisTemplate.hasKey(PREFIX + "billing:dev:before")).isTrue();
            status.setRollbackOnly();
        });
        assertThat(redisTemplate.hasKey(PREFIX + "billing:dev:before")).isTrue();
        assertThat(service.getById(original.id())).isEqualTo(original);
        assertThatThrownBy(() -> service.getByKey("billing", "dev", "after"))
                .isInstanceOf(ConfigurationNotFoundException.class);
    }

    @Test
    void duplicateRenameLeavesBothEntriesUnchanged() {
        var first = cached("first");
        var second = cached("second");
        assertThatThrownBy(() -> service.update(first.id(), request("billing", "dev", "second")))
                .isInstanceOf(DuplicateConfigurationException.class);
        assertThat(service.getById(first.id())).isEqualTo(first);
        assertThat(service.getById(second.id())).isEqualTo(second);
        assertThat(redisTemplate.hasKey(PREFIX + "billing:dev:first")).isTrue();
        assertThat(redisTemplate.hasKey(PREFIX + "billing:dev:second")).isTrue();
    }

    @Test
    void expirationForcesRefill() {
        var original = cached("ttl");
        String key = PREFIX + "billing:dev:ttl";
        assertThat(redisTemplate.getExpire(key)).isBetween(1L, 300L);
        redisTemplate.expire(key, Duration.ofMillis(100));
        await().atMost(Duration.ofSeconds(5)).until(() -> Boolean.FALSE.equals(redisTemplate.hasKey(key)));
        assertThat(service.getByKey("billing", "dev", "ttl")).isEqualTo(original);
        assertThat(redisTemplate.getExpire(key)).isPositive();
    }

    @Test
    void delimitersAndPercentEscapesDoNotCollide() {
        var a = service.create(request("a:b", "c", "d"));
        var b = service.create(request("a", "b:c", "d"));
        var c = service.create(request("a%3Ab", "c", "d"));
        assertThat(service.getByKey("a:b", "c", "d")).isEqualTo(a);
        assertThat(service.getByKey("a", "b:c", "d")).isEqualTo(b);
        assertThat(service.getByKey("a%3Ab", "c", "d")).isEqualTo(c);
    }

    @Test
    void filtersByEnvironmentAlone() {
        service.create(request("a", "target", "included"));
        service.create(request("a", "other", "excluded"));
        assertThat(service.list(Optional.empty(), Optional.of("target")))
                .extracting(ConfigurationResponse::configKey).containsExactly("included");
    }

    @Test
    void staleTransactionCannotOverwriteTheCommittedWinner() {
        var original = cached("race");
        try (var worker = Executors.newSingleThreadExecutor()) {
            assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                repository.findById(original.id()).orElseThrow();
                try {
                    worker.submit(() -> service.update(original.id(),
                            new ConfigurationRequest("billing", "dev", "race", "winner")))
                            .get(10, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
                service.update(original.id(), new ConfigurationRequest("billing", "dev", "race", "loser"),
                        com.martin.aleksandrov.configuration_management_service.service.ConfigurationTag.of(original.id(), original.version()));
            })).isInstanceOf(OptimisticLockingFailureException.class);
        }
        assertThat(service.getByKey("billing", "dev", "race").configValue()).isEqualTo("winner");
    }

    @Test
    void delayedReadCannotRefillAfterInvalidation() throws Exception {
        var original = service.create(request("billing", "dev", "late"));
        var loaded = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            var snapshot = repository.findById(original.id());
            loaded.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return snapshot;
        }).when(repository).findByApplicationAndEnvironmentAndConfigKey("billing", "dev", "late");
        try (var worker = Executors.newSingleThreadExecutor()) {
            var first = worker.submit(() -> service.getByKey("billing", "dev", "late"));
            try {
                assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
                service.update(original.id(), new ConfigurationRequest("billing", "dev", "late", "new"));
            } finally {
                release.countDown();
            }
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(original);
            assertThat(redisTemplate.hasKey(PREFIX + "billing:dev:late")).isFalse();
            assertThat(service.getByKey("billing", "dev", "late").configValue()).isEqualTo("new");
        }
    }

    @Test
    void concurrentColdReadsShareOneLoad() throws Exception {
        var original = service.create(request("billing", "dev", "cold"));
        var ready = new CountDownLatch(6);
        try (var pool = Executors.newFixedThreadPool(6)) {
            var reads = java.util.stream.IntStream.range(0, 6).mapToObj(index -> pool.submit(() -> {
                ready.countDown();
                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                return service.getByKey("billing", "dev", "cold");
            })).toList();
            for (var read : reads) {
                assertThat(read.get(10, TimeUnit.SECONDS)).isEqualTo(original);
            }
            verify(repository).findByApplicationAndEnvironmentAndConfigKey("billing", "dev", "cold");
        }
    }

    private ConfigurationResponse cached(String key) {
        service.create(request("billing", "dev", key));
        return service.getByKey("billing", "dev", key);
    }

    private ConfigurationRequest request(String app, String env, String key) {
        return new ConfigurationRequest(app, env, key, "enabled");
    }
}
