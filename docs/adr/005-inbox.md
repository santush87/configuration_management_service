# 5. Deduplicate at the consumer

## Context

A process can stop after Kafka acknowledges an event and before PostgreSQL records the acknowledgement.

## Decision

Treat delivery as repeatable. OutboxTest demonstrates inserting the event ID into a consumer-owned inbox with ON CONFLICT DO NOTHING and applying the effect only for a new ID in that same transaction.

## Alternatives considered

Producer idempotence cannot cover a fresh application send. In-memory deduplication disappears after a restart.

## Consequences

A consumer can commit its offset after its local transaction. Duplicate delivery then leaves a single database effect.

## Remaining limitations

The inbox is a reference test fixture. Real consumers need a deduplication horizon covering replays and separate idempotency for external effects.
