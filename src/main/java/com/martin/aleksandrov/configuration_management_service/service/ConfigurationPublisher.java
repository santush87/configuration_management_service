package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.common.errors.InterruptException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty("app.kafka.enabled")
public class ConfigurationPublisher {
    private static final Logger log = LoggerFactory.getLogger(ConfigurationPublisher.class);
    private final KafkaTemplate<String, ConfigurationEvent> kafka;
    private final String topic;
    private final Outbox store;
    private final OutboxSettings settings;
    private final MeterRegistry metrics;
    private volatile boolean stopping;

    public ConfigurationPublisher(KafkaTemplate<String, ConfigurationEvent> kafka,
                                  @Value("${app.kafka.topic}") String topic,
                                  Outbox store, OutboxSettings settings, MeterRegistry metrics) {
        this.kafka = kafka;
        this.topic = topic;
        this.store = store;
        this.settings = settings;
        this.metrics = metrics;
    }

    @EventListener(ContextClosedEvent.class)
    public void stop() {
        stopping = true;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval}", initialDelayString = "${app.outbox.initial-delay:1s}")
    public void poll() {
        for (int i = 0; i < settings.batchSize() && !stopping && !Thread.currentThread().isInterrupted(); i++) {
            var next = store.claim();
            if (next.isEmpty()) {
                return;
            }
            deliver(next.get());
        }
    }

    private void deliver(Outbox.Claim claim) {
        var event = claim.event();
        if (claim.attempt() > 1) {
            metrics.counter("configuration.outbox.retries").increment();
        }
        try {
            kafka.send(topic, event.id().toString(), event).get(4, TimeUnit.SECONDS);
        } catch (InterruptedException | InterruptException interrupted) {
            // The broker outcome is unknown. A successor can reclaim this row after lease expiry.
            Thread.currentThread().interrupt();
            outcome("interrupted");
            return;
        } catch (ExecutionException | TimeoutException | RuntimeException failure) {
            var cause = failure instanceof ExecutionException && failure.getCause() != null
                    ? failure.getCause() : failure;
            String category = cause.getClass().getSimpleName();
            boolean owned = store.fail(claim, category);
            outcome(owned ? "failed" : "lease_lost");
            log.warn("Publication failed eventId={} attempt={} cause={} leaseOwned={}",
                    event.eventId(), claim.attempt(), category, owned);
            return;
        }

        // A database error here must leave the lease intact for replay, even after an acknowledgement.
        if (store.published(claim)) {
            outcome("sent");
            metrics.timer("configuration.outbox.publication").record(Duration.between(event.timestamp(), Instant.now()));
        } else {
            outcome("lease_lost");
        }
    }

    private void outcome(String result) {
        metrics.counter("configuration.events", "outcome", result).increment();
    }

    @Scheduled(fixedDelayString = "5s")
    public void sample() {
        store.sample();
    }

    @Scheduled(fixedDelayString = "1h", initialDelayString = "1m")
    public void retain() {
        store.cleanup();
    }
}
