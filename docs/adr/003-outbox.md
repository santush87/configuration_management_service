# 3. Use a transactional outbox

## Context

A Kafka outage previously exhausted the in-memory publisher and lost a committed create.

## Decision

With Kafka enabled, insert a JSONB event in the same PostgreSQL transaction as the mutation. Claim one eligible head per statement with SKIP LOCKED, a UUID token and a lease. Wait for Kafka outside the database transaction and mark success only after acknowledgement.

## Alternatives considered

An after-commit callback has no durable retry state. CDC would require an additional operational component.

## Consequences

Failures back off to a limit. FAILED blocks successors until admin recovery. Cleanup only removes published rows. Lightweight writes skip event creation and leave the backlog untouched.

## Remaining limitations

A lease fences database updates, not Kafka. An expired send or lost acknowledgement can produce duplicates. A persistent outage needs capacity monitoring and operator intervention.
