package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConfigurationPublisherTest {
    private final ConfigurationEvent event = new ConfigurationEvent(ConfigurationEvent.Type.CREATED,
            11L, "app", "dev", "key", 0L, Instant.now(), UUID.randomUUID(), 1, 1);
    private final Outbox.Claim claim = new Outbox.Claim(event, UUID.randomUUID(), 2);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final OutboxSettings settings = new OutboxSettings(2, 3, 30, 500, 3000, 7);
    @Mock KafkaTemplate<String, ConfigurationEvent> kafka;
    @Mock CompletableFuture<SendResult<String, ConfigurationEvent>> future;
    @Mock Outbox store;
    private ConfigurationPublisher publisher;

    @BeforeEach
    void setup() {
        publisher = new ConfigurationPublisher(kafka, "topic", store, settings, metrics);
    }

    private void arrangeClaim() {
        when(store.claim()).thenReturn(Optional.of(claim)).thenReturn(Optional.empty());
        when(kafka.send("topic", "11", event)).thenReturn(future);
    }

    @Test
    void backoffDoublesUntilCapped() {
        assertThat(settings.retryDelay(1)).isEqualTo(500);
        assertThat(settings.retryDelay(2)).isEqualTo(1000);
        assertThat(settings.retryDelay(100)).isEqualTo(3000);
    }

    @Test
    void timeoutReschedulesWithoutMarkingPublished() throws Exception {
        arrangeClaim();
        when(future.get(4, TimeUnit.SECONDS)).thenThrow(new TimeoutException());
        when(store.fail(claim, "TimeoutException")).thenReturn(true);
        publisher.poll();
        verify(store).fail(claim, "TimeoutException");
        verify(store, never()).published(any());
        assertThat(metrics.get("configuration.outbox.retries").counter().count()).isOne();
    }

    @Test
    void interruptionLeavesClaimForRestart() throws Exception {
        arrangeClaim();
        when(future.get(4, TimeUnit.SECONDS)).thenThrow(new InterruptedException());
        try {
            publisher.poll();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verify(store, never()).published(any());
        verify(store, never()).fail(any(), anyString());
        verify(store).claim();
    }

    @Test
    void gracefulStopFinishesCurrentAckAndLeavesBacklogUnclaimed() throws Exception {
        arrangeClaim();
        when(future.get(4, TimeUnit.SECONDS)).thenAnswer(invocation -> {
            publisher.stop();
            return null;
        });
        when(store.published(claim)).thenReturn(true);
        publisher.poll();
        publisher.poll();
        verify(store).claim();
        verify(store).published(claim);
    }

    @Test
    void crashAfterAckIsReplayable() {
        arrangeClaim();
        when(store.published(claim)).thenThrow(new IllegalStateException("database offline"));
        assertThatThrownBy(publisher::poll).isInstanceOf(IllegalStateException.class);
        verify(store, never()).fail(any(), anyString());
    }

    @Test
    void workerCannotExceedBatchSize() {
        when(store.claim()).thenReturn(Optional.of(claim));
        when(kafka.send("topic", "11", event)).thenReturn(CompletableFuture.completedFuture(null));
        publisher.poll();
        verify(store, times(2)).claim();
        verify(store, times(2)).published(claim);
    }
}
