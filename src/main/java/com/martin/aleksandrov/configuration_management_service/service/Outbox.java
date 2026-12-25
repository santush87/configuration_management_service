package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEntry;
import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class Outbox {
    public record Claim(ConfigurationEvent event, UUID token, int attempt) {}

    private final JdbcTemplate db;
    private final JsonMapper json;
    private final OutboxSettings settings;
    private final boolean enabled;
    private final AtomicLong pending;
    private final AtomicLong failed;
    private final AtomicLong oldest;

    public Outbox(JdbcTemplate db, JsonMapper json, OutboxSettings settings, MeterRegistry metrics,
                  @Value("${app.kafka.enabled}") boolean enabled) {
        this.db = db;
        this.json = json;
        this.settings = settings;
        this.enabled = enabled;
        pending = metrics.gauge("configuration.outbox.pending", new AtomicLong());
        failed = metrics.gauge("configuration.outbox.failed", new AtomicLong());
        oldest = metrics.gauge("configuration.outbox.oldest.seconds", new AtomicLong());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(ConfigurationEntry entry, ConfigurationEvent.Type type) {
        if (!enabled) {
            return;
        }
        // The configuration INSERT, UPDATE or DELETE has already acquired the row lock.
        long sequence = db.queryForObject("select nextval('configuration_event_sequence')", Long.class);
        var event = new ConfigurationEvent(type, entry.getId(), entry.getApplication(), entry.getEnvironment(),
                entry.getConfigKey(), entry.getVersion(), Instant.now(), UUID.randomUUID(), sequence, 1);
        db.update("""
                insert into configuration_outbox
                  (event_id, aggregate_id, aggregate_type, aggregate_version, event_sequence,
                   event_type, schema_version, payload)
                values (?, ?, 'Configuration', ?, ?, ?, ?, cast(? as jsonb))
                """, event.eventId(), event.id(), event.version(), sequence,
                type.name(), event.schemaVersion(), json.writeValueAsString(event));
    }

    // One atomic statement, one lease. No database lock is held during the Kafka send.
    @Transactional(propagation = Propagation.NEVER)
    public Optional<Claim> claim() {
        var token = UUID.randomUUID();
        return db.query("""
                with head as (
                    select e.event_id from configuration_outbox e
                    where ((e.publication_status = 'PENDING' and e.next_attempt_at <= now())
                       or (e.publication_status = 'PROCESSING' and e.lease_until <= now()))
                      and not exists (
                        select 1 from configuration_outbox older
                        where older.aggregate_id = e.aggregate_id
                          and older.event_sequence < e.event_sequence
                          and older.publication_status <> 'PUBLISHED')
                    order by e.event_sequence
                    limit 1 for update of e skip locked
                )
                update configuration_outbox e set publication_status = 'PROCESSING', claim_token = ?,
                    lease_until = now() + ? * interval '1 second', attempt_count = attempt_count + 1
                from head where e.event_id = head.event_id
                returning e.payload, e.attempt_count
                """, (rs, row) -> new Claim(json.readValue(rs.getString(1), ConfigurationEvent.class),
                token, rs.getInt(2)), token, settings.leaseSeconds()).stream().findFirst();
    }

    public boolean published(Claim claim) {
        return db.update("""
                update configuration_outbox set publication_status='PUBLISHED', published_at=now(),
                    last_failure=null, claim_token=null, lease_until=null
                where event_id=? and claim_token=? and lease_until > now()
                """, claim.event().eventId(), claim.token()) == 1;
    }

    public boolean fail(Claim claim, String category) {
        return db.update("""
                update configuration_outbox set publication_status=?, last_failure=?,
                    next_attempt_at=now() + ? * interval '1 millisecond', claim_token=null, lease_until=null
                where event_id=? and claim_token=? and lease_until > now()
                """, claim.attempt() >= settings.maxAttempts() ? "FAILED" : "PENDING", category,
                settings.retryDelay(claim.attempt()), claim.event().eventId(), claim.token()) == 1;
    }

    public boolean requeue(UUID id) {
        return enabled && db.update("""
                update configuration_outbox set publication_status='PENDING', attempt_count=0,
                    next_attempt_at=now(), last_failure=null
                where event_id=? and publication_status='FAILED'
                """, id) == 1;
    }

    public int cleanup() {
        return db.update("""
                delete from configuration_outbox where publication_status='PUBLISHED' and event_id in (
                  select event_id from configuration_outbox
                  where publication_status='PUBLISHED' and published_at < now() - ? * interval '1 day'
                  order by published_at limit 1000 for update skip locked)
                """, settings.retentionDays());
    }

    public void sample() {
        db.query("""
                select count(*) filter (where publication_status <> 'FAILED'),
                       count(*) filter (where publication_status = 'FAILED'),
                       extract(epoch from now() - min(created_at) filter (where publication_status <> 'FAILED'))
                from configuration_outbox where publication_status <> 'PUBLISHED'
                """, rs -> {
            pending.set(rs.getLong(1));
            failed.set(rs.getLong(2));
            oldest.set(rs.getLong(3));
        });
    }
}
