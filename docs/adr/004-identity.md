# 4. Separate logical identity, version and order

## Context

A delete shares the last update's optimistic version. A retry should still represent the same change.

## Decision

Give each event a UUID, snapshot the JPA version as version and allocate eventSequence from a noncycling PostgreSQL sequence after the row mutation acquires the lock. Preserve the decimal ID as Kafka key.

## Alternatives considered

Version alone conflates update and delete. MAX plus one can reuse a deleted sequence. Timestamps can tie.

## Consequences

The global sequence is strictly increasing for mutations of a single ID, with gaps. No-op replacements emit no event. A later event waits for every earlier event of that ID to be published.

## Remaining limitations

Sequence values across IDs do not imply commit order. Keep the sequence with the database when restoring backups. Late duplicate records can arrive after newer events.
