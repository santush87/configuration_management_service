## Configuration Management Service

Simple configuration management API for microservices, with Kafka publication, Redis caching,
and a lightweight Java client SDK.

### Stages
- Stage 1: core CRUD API, schema, validation, and error handling
- Stage 2: Kafka publication + retry, Redis cache for hot lookups
- Stage 3: client SDK and OpenAPI documentation
- Stage 4: observability + Docker Compose profiles for local dev

### Run locally
1. Start infrastructure:
   - Default (Postgres + Redis): `docker compose up -d`
   - With Kafka: `docker compose --profile kafka up -d`
2. Run the app:
   - Gradle: `gradle bootRun`

### Gradle wrapper
Use the Gradle wrapper:
`./gradlew bootRun`

### API documentation
- Swagger UI: `http://localhost:8080/swagger-ui.html`
- OpenAPI JSON: `http://localhost:8080/v3/api-docs`

### Client SDK usage
```java
ConfigurationClient client = new ConfigurationClient("http://localhost:8080");
ConfigurationResponse response = client.getByKey("billing", "dev", "feature_x");
```

### Notes
- Database schema is managed by Flyway in `src/main/resources/db/migration`
- Cache lookup key format: `application:environment:configKey`
