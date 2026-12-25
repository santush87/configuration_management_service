# 1. PostgreSQL owns configuration state

## Context

Lookups use three editable strings. Notifications must keep a stable identity across renames and deletion.

## Decision

Use a generated numeric primary key and a database unique constraint on application, environment and configuration key. Flush the JPA row before capturing its version and UTC timestamps. Flyway owns the schema, Hibernate validates it.

## Alternatives considered

A natural primary key would change on rename. Application-only uniqueness checks race on insert.

## Consequences

Concurrent duplicates fail as conflicts. V4 supports default ID ordering on common filtered pages. ID reads bypass Redis.

## Remaining limitations

Offset pagination can shift under concurrent writes and large offsets remain expensive. Index builds need a maintenance plan on large databases.
