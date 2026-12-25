# Operations and recovery

## Local configuration

See [Compose](../compose.yaml), [the Kafka override](../compose.kafka.yaml), [the environment template](../.env.example) and [application settings](../src/main/resources/application.properties).

| Variable | Use |
| --- | --- |
| `APP_PORT`, `POSTGRES_PORT`, `REDIS_PORT`, `KAFKA_PORT` | Compose loopback ports 18081, 15432, 16379, 19092. Containers use internal addresses. |
| `DB_PASSWORD` | Required for PostgreSQL and the application. Changing the environment does not rotate an initialized database password. |
| `SPRING_PROFILES_ACTIVE` | Compose selects `local`. Use it alone. The default profile requires JWT configuration. |
| `APP_SECURITY_READER`, `APP_SECURITY_WRITER`, `APP_SECURITY_ADMIN` | Distinct development bearer tokens, generated at runtime. Replace all three and recreate the app to rotate them. |
| `APP_SECURITY_ISSUER`, `APP_SECURITY_AUDIENCE`, `APP_SECURITY_JWKS` | Required outside local mode. Configure the exact issuer, API audience and trusted HTTPS JWK set URI. |
| `LOOKUP_TTL` | Positive cache TTL, at least 1 ms, default 300s. |
| `SERVER_PORT`, `DB_URL`, `DB_USER` | Host JVM defaults to 18081, `jdbc:postgresql://localhost:15432/configdb` and `config_user`. |
| `REDIS_HOST`, `REDIS_PORT` | Host JVM defaults to localhost and 16379. |
| `KAFKA_ENABLED`, `KAFKA_BOOTSTRAP_SERVERS`, `KAFKA_TOPIC` | Host JVM defaults to false, localhost:19092 and config-updates. Full Compose enables the broker at kafka:9092. |
| `OUTBOX_POLL_INTERVAL`, `OUTBOX_BATCH_SIZE` | Delay after a poll, default 500ms. Up to 20 individual claims per poll by default. |
| `OUTBOX_MAX_ATTEMPTS` | 10 by default. Each claim increments the attempt number. |
| `OUTBOX_INITIAL_DELAY_MS`, `OUTBOX_MAX_DELAY_MS` | Retry after 500 ms, doubling to a cap of 60,000 ms by default. |
| `OUTBOX_LEASE_SECONDS` | 30 by default, minimum 15. Keep above producer blocking and acknowledgement timeouts. |
| `OUTBOX_RETENTION_DAYS` | Defaults to 7. Hourly cleanup deletes up to 1,000 expired published rows per instance. |

For a host JVM, start only PostgreSQL and Redis in Compose. Export the database password and development tokens in the JVM environment with `SPRING_PROFILES_ACTIVE=local`. Gradle does not read Compose's `.env` automatically. Run `./gradlew --max-workers=1 bootRun`. Match the database and Redis ports if changed.

## Delivery policy

In full mode each successful mutation flushes the optimistic version and inserts a JSONB snapshot. The insert participates in the same transaction. The relay uses a short, atomic `FOR UPDATE SKIP LOCKED` claim, then releases the connection before sending. Older unpublished rows for the same ID prevent a new claim. Other IDs can progress. A new lease token prevents stale workers from updating a reclaimed row. The sequence is global, durable and can have gaps. Only per-ID order is meaningful.

Kafka uses `acks=all` and producer idempotence. The client can retry twice within a 3 s delivery window. The relay separately allows 2 s for producer resources and waits up to 4 s for the acknowledgement. On a send failure it records the exception category and schedules the next attempt or marks the row `FAILED`. A failed head blocks its ID. Neither pending nor failed events expire.

Shutdown stops new claims. The scheduler has an eight-second termination wait. A crash, interruption or failure to record an acknowledgement leaves work reclaimable after lease expiry. A lost acknowledgement can trigger another delivery with the same event ID and sequence. A delayed duplicate may arrive after newer records. A consumer should insert the event ID into a durable inbox, apply the effect in the same database transaction only for a new ID, then commit the Kafka offset. See the [duplicate test](../src/test/java/com/martin/aleksandrov/configuration_management_service/OutboxTest.java).

Lightweight mode skips new outbox inserts and pauses polling, retention and requeue. Switching back resumes existing work. Changes made while disabled are absent from the stream. Avoid mixing modes across replicas sharing a database.

## Recover a failed head

Restore broker connectivity and check that `config-updates` exists with the intended partition count. Use an authorized database session to locate failed events without reading configuration values.

```sql
SELECT event_id, aggregate_id, event_type, event_sequence, attempt_count, last_failure
FROM configuration_outbox
WHERE publication_status = 'FAILED'
ORDER BY event_sequence
LIMIT 50;
```

An admin can send `POST /api/outbox/{eventId}/retry`. Success returns 204 and resets the attempt count for the original event. A missing, active, published or otherwise ineligible row returns 409. This is asynchronous. Check the row and the oldest pending age before declaring recovery. Never manually mark an unacknowledged event as published.

### Reproduce the outage

Use a **new disposable project** with the generated `.env` from the [quick start](../README.md#quick-start) and free host ports. This test interrupts Kafka and Redis and restarts the application. It refuses unrelated directories, a nonempty configuration table and projects without the `cms-check-` prefix.

```bash
export COMPOSE_PROJECT_NAME="cms-check-$(openssl rand -hex 6)"
export OUTBOX_MAX_ATTEMPTS=2
docker compose -f compose.yaml -f compose.kafka.yaml up -d --build --wait
./scripts/smoke.sh full
./scripts/recovery.sh
docker compose -f compose.yaml -f compose.kafka.yaml down
unset COMPOSE_PROJECT_NAME OUTBOX_MAX_ATTEMPTS
```

The [recovery test](../scripts/recovery.sh) confirms the HTTP write and database row while Kafka is down, restarts the server, waits for exhaustion, restores Kafka and requests deletion. The blocked deletion becomes eligible only after the admin retries the create and Kafka acknowledges it. The consumer checks the original UUID, ID, version zero on both events and strictly increasing sequences. A second fixture checks Redis failure, fallback and recovery. The stop command preserves volumes.

## Probes and metrics

- `/actuator/health/liveness` checks application liveness. `/actuator/health/readiness` also requires PostgreSQL. Redis and Kafka outages do not block authoritative reads or writes. The aggregate health endpoint can still report Redis as down.
- `/actuator/health` shows components to admins. Anonymous probes expose status. Kafka health is checked on the broker. The service reports relay outcomes and backlog in full mode.
- `/actuator/metrics` and `/actuator/prometheus` require admin access. Each HTTP response includes a generated `X-Request-ID` for matching request logs. Relay warnings use event IDs. Neither is a metric label.
- Backlog gauges are sampled every five seconds in full mode. Multiple replicas see the same backlog, so use a maximum across replicas. Outcome counters are per process and may only appear after the first matching request.

```promql
sum by (method, status) (rate(configuration_requests_total[5m]))
sum by (result) (rate(configuration_cache_total[5m]))
sum by (operation) (increase(configuration_redis_failures_total[5m]))
sum by (type) (increase(configuration_conflicts_total[5m]))
sum by (outcome) (rate(configuration_events_total[5m]))
sum(increase(configuration_outbox_retries_total[5m]))
max(configuration_outbox_pending)
max(configuration_outbox_failed)
max(configuration_outbox_oldest_seconds)
sum(rate(configuration_outbox_publication_seconds_sum[5m])) / sum(rate(configuration_outbox_publication_seconds_count[5m]))
```

Publication timing covers event creation through acknowledgement and recording success. Backlog, retries and blocked predecessors all contribute. Monitor failed rows and disk capacity. A single local broker has no replica redundancy. Cache eviction retries run locally every two seconds, up to 32 at a time with a queue capacity of 1,024. A full queue increments `configuration_cache_dropped_total`. Entries can remain stale until TTL expiry after failure or process loss.
