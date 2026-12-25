FROM eclipse-temurin:26.0.2.1_1-jdk-noble AS build
WORKDIR /workspace
COPY gradlew settings.gradle build.gradle ./
COPY gradle/ gradle/
RUN chmod +x gradlew && ./gradlew --no-daemon --version
COPY configuration-client/build.gradle configuration-client/
COPY configuration-client/src/main/ configuration-client/src/main/
COPY src/main/ src/main/
RUN --mount=type=cache,target=/root/.gradle/caches ./gradlew --no-daemon --max-workers=1 :bootJar

FROM eclipse-temurin:26.0.2.1_1-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/build/libs/configuration-service.jar app.jar
USER 10001:10001
EXPOSE 18081
ENTRYPOINT ["java", "-jar", "app.jar"]
