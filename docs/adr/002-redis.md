# 2. Fence cache fills after commit

## Context

A reader can load version zero, pause while another request commits and evicts it, then cache the old snapshot.

## Decision

Reserve a random per-lookup generation in Redis before loading. A Lua script stores the response with NX and a TTL only if that generation survives. After commit, DEL removes the value and generation atomically per identity. Retry failed evictions on a bounded local queue.

## Alternatives considered

Deleting only the value allowed the reproduced race. A distributed mutex would couple writers to readers and require lease recovery.

## Consequences

In-process striped monitors coalesce successful cold reads. Readers on separate instances can still query concurrently. Redis failure falls back to PostgreSQL.

## Remaining limitations

The database commit and DEL are separate. Failed evictions, crashes, or a full queue may leave stale values until expiry. A read already in flight can return its earlier snapshot. The multi-key scripts target standalone Redis.
