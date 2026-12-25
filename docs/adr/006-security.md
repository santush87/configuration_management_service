# 6. Stateless bearer authentication

## Context

The API now distinguishes reads, writes and administration. Local development needs to run without an identity provider.

## Decision

Use Spring Security resource server with RS256, a configured JWK set, issuer, audience, required expiration and validity checks. Map roles to CONFIG_READER, CONFIG_WRITER and CONFIG_ADMIN. Only the explicit local profile accepts three separate runtime bearer tokens.

## Alternatives considered

Running a custom issuer would increase scope. An anonymous development API would bypass authorization tests.

## Consequences

Existing callers need a bearer token. Health probes expose status. Metrics and recovery require admin. The local profile must run alone.

## Remaining limitations

Local credentials have no built-in expiry. Use HTTPS and trusted identity infrastructure outside local development. Roles are global across applications.
