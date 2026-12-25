# 7. Expose optimistic versions through HTTP

## Context

Two clients may edit the same representation after separate reads.

## Decision

Generate a strong JSON representation tag from a format revision, ID and version. Check optional If-Match in the write transaction. Keep JPA version predicates for races after validation. Spring MVC handles conditional GET.

## Alternatives considered

Mandatory preconditions would break unconditional clients. A separate version field in a request body would duplicate HTTP semantics.

## Consequences

A stale conditional write returns 412. A concurrent unconditioned conflict returns 409. Clients can reuse an unchanged representation after 304.

## Remaining limitations

Unconditional replacement can overwrite earlier edits. Bump the format revision if representation serialization changes. Use ID reads for authoritative preconditions.
