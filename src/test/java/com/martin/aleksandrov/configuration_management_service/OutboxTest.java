package com.martin.aleksandrov.configuration_management_service;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationRequest;
import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEvent;
import com.martin.aleksandrov.configuration_management_service.service.ConfigurationPublisher;
import com.martin.aleksandrov.configuration_management_service.service.ConfigurationService;
import com.martin.aleksandrov.configuration_management_service.service.Outbox;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"app.kafka.enabled=true", "spring.kafka.admin.auto-create=false",
        "app.outbox.initial-delay=1h", "app.outbox.max-attempts=2"})
class OutboxTest extends DatabaseTest {
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired ConfigurationService service;
    @Autowired Outbox store;
    @Autowired ConfigurationPublisher relay;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @MockitoBean KafkaTemplate<String, ConfigurationEvent> kafka;

    @BeforeEach
    void isolate() {
        // This class owns a dedicated disposable Testcontainers database.
        db.update("delete from configuration_outbox");
    }

    private long create(String key) {
        return service.create(new ConfigurationRequest("billing", "qa", key, "never-in-payload")).id();
    }

    @Test
    void unchangedReplacementProducesNoPhantomVersionOrEvent() {
        long id = create("unchanged");
        var same = service.update(id, new ConfigurationRequest("billing", "qa", "unchanged", "never-in-payload"));
        assertThat(same.version()).isZero();
        assertThat(count("PENDING")).isOne();
    }

    @Test
    void transactionRollsBackBothWrites() {
        tx.executeWithoutResult(status -> {
            create("rollback");
            assertThat(count("PENDING")).isOne();
            status.setRollbackOnly();
        });
        assertThat(count("PENDING")).isZero();
        assertThat(db.queryForObject("select count(*) from config_entries where config_key='rollback'", Long.class)).isZero();
    }

    @Test
    void outageBlocksOnlyTheFailedAggregateUntilAdminRecovery() {
        long id = create("outage");
        service.update(id, new ConfigurationRequest("billing", "qa", "renamed", "changed"));
        service.delete(id);
        var first = store.claim().orElseThrow();
        store.fail(first, "TimeoutException");
        assertThat(store.claim()).isEmpty();
        due();
        when(kafka.send(anyString(), eq(Long.toString(id)), any(ConfigurationEvent.class)))
                .thenAnswer(invocation -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    return CompletableFuture.failedFuture(new IllegalStateException("private"));
                });
        relay.poll();
        assertThat(count("FAILED")).isOne();
        assertThat(store.claim()).isEmpty();
        var other = create("other");
        var independent = store.claim().orElseThrow();
        assertThat(independent.event().id()).isEqualTo(other);
        assertThat(store.published(independent)).isTrue();
        var recovery = org.springframework.web.client.RestClient.create("http://localhost:" + port).post()
                .uri("/api/outbox/{eventId}/retry", first.event().eventId())
                .headers(h -> h.setBearerAuth(ADMIN)).retrieve().toBodilessEntity();
        assertThat(recovery.getStatusCode().value()).isEqualTo(204);
        assertThat(store.requeue(first.event().eventId())).isFalse();
        var recovered = store.claim().orElseThrow();
        assertThat(recovered.event()).isEqualTo(first.event());
        store.published(recovered);
        var update = store.claim().orElseThrow();
        store.published(update);
        var deletion = store.claim().orElseThrow();
        assertThat(deletion.event().version()).isEqualTo(update.event().version());
        assertThat(deletion.event().eventSequence()).isGreaterThan(update.event().eventSequence());
        assertThat(deletion.event().eventId()).isNotEqualTo(update.event().eventId());
        assertThat(db.queryForObject("select count(*) from configuration_outbox where jsonb_exists(payload, 'configValue')", Long.class)).isZero();
    }

    @Test
    void expiredLeaseReplaysSameEventAndFencesOldWorker() {
        create("crash");
        var old = store.claim().orElseThrow();
        assertThat(store.claim()).isEmpty();
        db.update("update configuration_outbox set lease_until=now()-interval '1 minute'");
        var replay = store.claim().orElseThrow();
        assertThat(replay.event()).isEqualTo(old.event());
        assertThat(store.published(old)).isFalse();
        assertThat(store.fail(old, "stale")).isFalse();
        assertThat(store.published(replay)).isTrue();

        // Simulate a consumer committing its inbox entry and side effect atomically.
        db.execute("create table if not exists test_inbox(event_id uuid primary key)");
        db.execute("create table if not exists test_effects(event_id uuid)");
        for (var delivery : java.util.List.of(old, replay)) {
            UUID id = delivery.event().eventId();
            tx.executeWithoutResult(status -> {
                if (db.update("insert into test_inbox values (?) on conflict do nothing", id) == 1) {
                    db.update("insert into test_effects values (?)", id);
                }
            });
        }
        assertThat(db.queryForObject("select count(*) from test_effects where event_id=?", Long.class,
                old.event().eventId())).isOne();
    }

    @Test
    void concurrentWorkersCannotShareAClaim() throws Exception {
        create("concurrent");
        var barrier = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var results = java.util.stream.IntStream.range(0, 2).mapToObj(i -> workers.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return store.claim().isPresent();
            })).toList();
            assertThat(java.util.List.of(results.getFirst().get(10, TimeUnit.SECONDS),
                    results.getLast().get(10, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
    }

    @Test
    void retentionNeverDeletesFailedOrPendingEventsOrResetsSequence() {
        long id = create("retention");
        var published = store.claim().orElseThrow();
        store.published(published);
        create("retained-failure");
        db.update("update configuration_outbox set publication_status='FAILED' where publication_status='PENDING'");
        create("retained-pending");
        db.update("update configuration_outbox set published_at=now()-interval '90 days' where publication_status='PUBLISHED'");
        assertThat(store.cleanup()).isOne();
        assertThat(count("FAILED")).isOne();
        assertThat(count("PENDING")).isOne();
        service.delete(id);
        assertThat(db.queryForObject("select event_sequence from configuration_outbox where aggregate_id=?", Long.class, id))
                .isGreaterThan(published.event().eventSequence());
    }

    private long count(String status) {
        return db.queryForObject("select count(*) from configuration_outbox where publication_status=?", Long.class, status);
    }

    private void due() {
        db.update("update configuration_outbox set next_attempt_at=now() where publication_status='PENDING'");
    }
}
