# Configuration Management Service

An HTTP API and Java SDK for sharing application settings across environments. A billing client can enable `feature_x` in `dev` without changing production. Operators can rename the key without changing its ID. Consumers receive change metadata and can retrieve the current value by ID.

[Quick start](#quick-start) · [Access](#access) · [REST API](#rest-api) · [Java SDK](#java-sdk) · [Delivery and consistency](#delivery-and-consistency) · [Verification](#verification)

```mermaid
flowchart LR
    Client[HTTP or Java SDK] --> Security[Spring Security]
    Security --> API[Spring MVC]
    API --> Service[ConfigurationService]
    Service -->|lookup| Cache[(Redis)]
    Service -->|one transaction| DB[(PostgreSQL)]
    DB -->|outbox claims| Relay[ConfigurationPublisher]
    Relay -->|full mode| Kafka[Kafka]
    Kafka --> Consumer[Consumer with inbox]
```

The root Gradle project is a single Spring Boot application. [configuration-client](configuration-client/build.gradle) is an independent Java library containing the client and shared DTOs. The server depends on the library. PostgreSQL owns state. Redis accelerates composite lookups. A scheduled relay delivers events from a PostgreSQL outbox in full mode.

## Quick start

Use Docker with Compose supporting `up --wait`, Bash, OpenSSL, curl and jq. Docker builds the service from source. Use JDK 25 for local builds and the standalone SDK example. Ports bind to loopback. Local Redis and Kafka use plaintext. Use non-secret configuration values.

In a fresh checkout, generate credentials once. Keep the ignored `.env` with its database volume. For an older checkout retain the database password and add any missing `APP_SECURITY_*` settings with separate random values. Do not commit the generated file.

```bash
if [ ! -e .env ]; then
  (umask 077; set -eC; {
    cat .env.example
    for name in DB_PASSWORD APP_SECURITY_READER APP_SECURITY_WRITER APP_SECURITY_ADMIN; do
      printf '%s=%s\n' "$name" "$(openssl rand -hex 32)"
    done
  } > .env)
fi
```

**Lightweight** runs PostgreSQL, Redis and the application with local authentication. Kafka, the relay and new outbox inserts are disabled.

```bash
docker compose config --quiet
docker compose up -d --build --wait
./scripts/smoke.sh light
```

Run the examples below while the stack is up. Use `docker compose down` before switching modes. **Full** adds one Apache Kafka KRaft broker and enables durable publication.

```bash
docker compose -f compose.yaml -f compose.kafka.yaml config --quiet
docker compose -f compose.yaml -f compose.kafka.yaml up -d --build --wait
./scripts/smoke.sh full
```

Stop full mode with `docker compose -f compose.yaml -f compose.kafka.yaml down`. Both commands preserve named volumes. The default project is `cms-local`. Set `COMPOSE_PROJECT_NAME` and free host ports for another checkout. Use a fresh project for a major PostgreSQL upgrade. Never attach a PostgreSQL 15 volume to 18. Run the [smoke checks](scripts/smoke.sh) against an idle local stack.

## Access

**Compatibility change.** API callers must send `Authorization: Bearer <token>`. Compose explicitly selects the `local` profile, which accepts only the three generated tokens. Use Swagger's **Authorize** dialog with a local token from your own `.env`. Never use these tokens outside local development.

| Operation | Anonymous | CONFIG_READER | CONFIG_WRITER | CONFIG_ADMIN |
| --- | --- | --- | --- | --- |
| Health status and probes | Yes | Yes | Yes | Yes |
| GET by ID, lookup, list and page | No | Yes | Yes | Yes |
| POST create and PUT replace | No | No | Yes | Yes |
| DELETE and POST outbox retry | No | No | No | Yes |
| Health components, metrics, Prometheus | No | No | No | Yes |
| Swagger UI and OpenAPI | Local only | Local only | Local only | Yes |

Outside `local` the [resource server](src/main/java/com/martin/aleksandrov/configuration_management_service/config/SecurityConfig.java) requires `APP_SECURITY_ISSUER`, `APP_SECURITY_AUDIENCE` and `APP_SECURITY_JWKS`. Configure a trusted HTTPS issuer and JWK set URI. Use signed RS256 JWTs with matching `iss`, `aud`, required `exp`, valid `nbf` when present and a `roles` array such as `["CONFIG_READER"]`. Missing settings fail startup. Authentication failures return 401 and insufficient permissions return 403. Roles apply across all applications. See [settings and operations](docs/operations.md).

## REST API

[Base URL](http://localhost:18081/api/configurations) · [Swagger UI](http://localhost:18081/swagger-ui.html) · [OpenAPI JSON](http://localhost:18081/v3/api-docs)

| Method | Path relative to `/api/configurations` | Result |
| --- | --- | --- |
| POST | Base path | 201 with ID and ETag |
| GET | `/{id}` | PostgreSQL representation and ETag, or 304 |
| GET | `/lookup?application=billing&environment=dev&key=feature_x` | Cached representation and ETag, or 304 |
| GET | `?application=billing&environment=dev` | Original array contract, both filters optional |
| GET | `/page?page=0&size=20&sort=updatedAt&direction=desc` | Stable page DTO |
| PUT | `/{id}` | 200 with replacement and ETag |
| DELETE | `/{id}` | 204 |

Page filters `application`, `environment` and `configKey` are optional exact matches. Page numbers start at zero and are capped at 21,474,836 to bound the JPA offset. Size defaults to 20 and ranges from 1 to 100. Sort by `id` (default), `application`, `environment`, `configKey`, `version`, `createdAt` or `updatedAt`, using `asc` (default) or `desc`. Ties use ascending ID. Pages expose `content`, `page`, `size`, `totalElements`, `totalPages`, `first` and `last`. Concurrent changes may shift offsets.

All four input fields are nonblank. Application, environment and key are case-sensitive with length limits of 100, 50 and 150. Invalid input returns 400, missing entries 404, duplicates and unconditional optimistic conflicts 409. Errors use `status`, `message`, `details` and `timestamp`.

Use the strong ETag from GET by ID for `If-Match` on PUT or DELETE. An obsolete validator returns 412, including a version conflict during flush. A wildcard requires an existing entry. Preconditions are optional, so unconditional clients can overwrite a previous edit. Matching `If-None-Match` on an individual GET returns 304.

### Example lifecycle

Run in Bash on a fresh stack with the default ports. This example uses the returned ID, checks the old tag and verifies the old lookup disappears after rename.

```bash
(
  set -euo pipefail
  api=http://localhost:18081/api/configurations
  lookup="$api/lookup?application=billing&environment=dev&key="
  token=$(docker compose exec -T app printenv APP_SECURITY_ADMIN)
  call() { printf 'Authorization: Bearer %s\n' "$token" | curl -H @- "$@"; }
  tag() { call -fsS -D - -o /dev/null "$api/$id" | awk 'tolower($1)=="etag:" {sub(/\r$/,"",$2); print $2}'; }
  data='{"application":"billing","environment":"dev","configKey":"feature_x","configValue":"enabled"}'
  created=$(call -fsS -H 'Content-Type: application/json' -d "$data" "$api")
  id=$(jq -er '.id' <<< "$created")
  call -fsS "$api/$id" | jq -e '.configValue == "enabled"'
  call -fsS "${lookup}feature_x" | jq -e '.configValue == "enabled"'
  original=$(tag)
  test "$(call -sS -H "If-None-Match: $original" -o /dev/null -w '%{http_code}' "$api/$id")" = 304
  data=$(jq -c '.configValue="disabled"' <<< "$data")
  call -fsS -X PUT -H "If-Match: $original" -H 'Content-Type: application/json' \
    -d "$data" "$api/$id" | jq -e '.version == 1'
  call -fsS "${lookup}feature_x" | jq -e '.configValue == "disabled"'
  test "$(call -sS -X DELETE -H "If-Match: $original" -o /dev/null -w '%{http_code}' "$api/$id")" = 412
  data=$(jq -c '.configKey="feature_y"' <<< "$data")
  call -fsS -X PUT -H "If-Match: $(tag)" -H 'Content-Type: application/json' \
    -d "$data" "$api/$id" | jq -e '.version == 2'
  test "$(call -sS -o /dev/null -w '%{http_code}' "${lookup}feature_x")" = 404
  call -fsS "${lookup}feature_y" | jq -e --argjson id "$id" '.id == $id'
  call -fsS "$api/page?application=billing&environment=dev&configKey=feature_y&sort=id&direction=desc" |
    jq -e --argjson id "$id" '.content[0].id == $id'
  test "$(call -sS -X DELETE -H "If-Match: $(tag)" -o /dev/null -w '%{http_code}' "$api/$id")" = 204
  test "$(call -sS -o /dev/null -w '%{http_code}' "$api/$id")" = 404
)
```

Illustrative response after the rename

```json
{
  "id": 42, "application": "billing", "environment": "dev",
  "configKey": "feature_y", "configValue": "disabled", "version": 2,
  "createdAt": "2026-03-10T09:10:00Z", "updatedAt": "2026-03-10T09:11:00Z"
}
```

## Java SDK

[ConfigurationClient](configuration-client/src/main/java/com/martin/aleksandrov/configuration_management_service/client/ConfigurationClient.java) uses Spring RestClient over the JDK HTTP client. The token supplier is evaluated for every request. Default connect and read timeouts are 3 and 10 seconds. An overload accepts two durations. HTTP failures raise `ConfigurationClientException` with `status()`. Transport and decoding errors use `ConfigurationTransportException` with status zero. Null list filters are omitted.

Run the [standalone example](examples/Example.java) against either local stack. It creates a unique entry, checks lookup and 304, performs a conditional update, verifies the page and deletes its entry.

```bash
./gradlew --max-workers=1 :configuration-client:sdkDist
APP_SECURITY_ADMIN="$(docker compose exec -T app printenv APP_SECURITY_ADMIN)" \
  java -cp 'configuration-client/build/sdk/*' examples/Example.java
```

## Delivery and consistency

[ConfigurationService](src/main/java/com/martin/aleksandrov/configuration_management_service/service/ConfigurationService.java) writes the row and, in full mode, its event in one transaction. [Flyway](src/main/resources/db/migration) enforces composite uniqueness and a non-null optimistic version. V3 adds the outbox and V4 indexes filtered pages. UTC timestamps and version come from the flushed entity. An identical PUT makes no change.

```mermaid
sequenceDiagram
    participant C as Client
    participant A as Application
    participant D as PostgreSQL
    participant R as Redis
    C->>A: PUT with If-Match
    A->>D: Check version and flush mutation
    opt Full mode
        A->>D: Insert outbox event
    end
    D-->>A: Commit
    A->>R: Delete old and new lookup generations and values
    A-->>C: Committed representation and ETag
```

[LookupCache](src/main/java/com/martin/aleksandrov/configuration_management_service/service/LookupCache.java) escapes delimiters and caches successful lookups. A fill must still own the generation captured before its database read. Successful eviction prevents delayed stale refills across instances. Local striped monitors coalesce cold reads. Redis errors fall back to PostgreSQL. Eviction retries are bounded in memory. An outage, dropped retry or crash can leave a stale lookup until TTL expiry. Use GET by ID for an authoritative read.

```mermaid
flowchart LR
    Pending[Pending head] --> Claim[Short PostgreSQL lease]
    Claim --> Send[Send outside transaction]
    Send -->|acknowledged| Mark[Mark published]
    Send -->|transient failure| Delay[Backoff]
    Delay --> Pending
    Send -->|attempts exhausted| Failed[Failed head blocks successors]
    Failed -->|admin retry| Pending
    Claim -->|lease expires| Pending
```

[ConfigurationPublisher](src/main/java/com/martin/aleksandrov/configuration_management_service/service/ConfigurationPublisher.java) sends metadata to `config-updates` keyed by decimal configuration ID. Events retain `eventType`, `id`, `application`, `environment`, `configKey`, `version` and `timestamp`. They add `eventId`, `eventSequence` and `schemaVersion`. Values never enter the event payload. For create, update, rename and delete, versions can be `0,1,2,2` while sequences strictly increase for that ID.

**Kafka outage before and after.** The previous publisher lost a committed CREATED after retry exhaustion, allowing a later DELETED to arrive alone. The relay now retains the original event across restart. A failed head blocks its ID until an admin requeues it. After broker recovery the consumer receives CREATED before DELETED. An acknowledgement followed by a crash can produce a duplicate. Deduplicate by event ID in the same transaction as the consumer effect. Delivery depends on recovery and is not exactly once. Lightweight writes generate no history for later replay. Existing pending rows survive a mode switch.

See the [recovery procedure and PromQL examples](docs/operations.md), [outbox implementation](src/main/java/com/martin/aleksandrov/configuration_management_service/service/Outbox.java), [inbox test](src/test/java/com/martin/aleksandrov/configuration_management_service/OutboxTest.java) and [architecture decisions](docs/adr).

## Technology

| Area | Versions |
| --- | --- |
| Runtime and build | Java 25 LTS, Gradle 9.9.4, Spring Boot 4.2.1, Spring Framework 7.1.1, Spring Security 7.2.1 |
| Data | PostgreSQL 18.7, Flyway 12.11.0, Hibernate 7.4.18.Final, Spring Data JPA and Redis 4.2.1 |
| Cache and events | Redis 8.12.2, Apache Kafka 4.4.0, Spring Kafka 4.2.1 |
| API and tooling | Jackson Databind 3.2.3 on the server and 3.1.9 in the SDK distribution, springdoc 3.3.1, Micrometer 1.18.1, Lombok 1.18.48 |
| Verification | JUnit Jupiter 6.1.3, Mockito 5.24.0, AssertJ 3.27.7, Testcontainers 2.0.5, ArchUnit 1.5.1, JaCoCo 0.8.16 |

## Verification

Docker is required for the PostgreSQL, Redis and Kafka Testcontainers. Ports are dynamic.

```bash
./gradlew --no-daemon --max-workers=1 clean build :configuration-client:sdkDist :jacocoTestReport
./gradlew --max-workers=1 dependencies --configuration runtimeClasspath
```

The root coverage task combines both modules' class files and test execution data. Open `build/reports/jacoco/test/html/index.html` or read `build/reports/jacoco/test/jacocoTestReport.xml`. Each module has `build/reports/tests/test/index.html`.

- [Cache and concurrency](src/test/java/com/martin/aleksandrov/configuration_management_service/ConfigurationConsistencyTest.java) cover delayed refills, rollback, collisions, expiration and competing updates.
- [HTTP and Kafka](src/test/java/com/martin/aleksandrov/configuration_management_service/ConfigurationManagementServiceApplicationTests.java) exercise real records, roles, the SDK, filtering and conditional requests.
- [JWT tests](src/test/java/com/martin/aleksandrov/configuration_management_service/JwtApiTest.java) use ephemeral keys and a loopback JWK endpoint. [Relay tests](src/test/java/com/martin/aleksandrov/configuration_management_service/service/ConfigurationPublisherTest.java) cover timeouts, interruptions and shutdown.
- [GitHub Actions](.github/workflows/ci.yml) validates the wrapper and Compose, caches Gradle dependencies, builds both modules, runs tests and Docker checks, and uploads reports for pushes and pull requests. [Dependabot](.github/dependabot.yml) groups library, action and image updates. No deployment step is configured.
