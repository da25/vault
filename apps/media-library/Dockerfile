# Multi-stage Java 25 runtime image with Project Leyden AOT Cache (-XX:AOTCache)
# for Cloud Run Service (API) and Cloud Run Worker Pool (Temporal Workers).
FROM eclipse-temurin:25-jre-noble AS extract
WORKDIR /app

COPY app/build/libs/*.jar /tmp/app.jar
RUN java -Djarmode=tools -jar /tmp/app.jar extract --destination /app \
    && rm -f /tmp/app.jar

# Build-time Java 25 Leyden AOT training run (exact same JRE, GC, and /app classpath as runtime).
# Uses an ephemeral random Tink key, disables live DB/Temporal network calls, and clears
# BuildKit's injected OTEL_EXPORTER_OTLP_* env vars (e.g. unix:///dev/otel-grpc.sock).
RUN set -eu; \
    unset OTEL_EXPORTER_OTLP_ENDPOINT OTEL_EXPORTER_OTLP_TRACES_ENDPOINT OTEL_EXPORTER_OTLP_METRICS_ENDPOINT OTEL_EXPORTER_OTLP_LOGS_ENDPOINT OTEL_EXPORTER_OTLP_PROTOCOL; \
    KEY_B64="$( (printf '\032\040'; head -c 32 /dev/urandom) | base64 -w0 )"; \
    TINK_JSON="{\"primaryKeyId\":1,\"key\":[{\"keyData\":{\"typeUrl\":\"type.googleapis.com/google.crypto.tink.AesGcmKey\",\"value\":\"${KEY_B64}\",\"keyMaterialType\":\"SYMMETRIC\"},\"status\":\"ENABLED\",\"keyId\":1,\"outputPrefixType\":\"TINK\"}]}"; \
    java -XX:+UseG1GC \
      -XX:AOTCacheOutput=/app/app.aot \
      -Dspring.context.exit=onRefresh \
      -jar /app/app.jar \
      --spring.profiles.active=gcp \
      --spring.flyway.enabled=false \
      --spring.jooq.sql-dialect=POSTGRES \
      --spring.datasource.url=jdbc:postgresql://127.0.0.1:5432/vault \
      --spring.datasource.username=aot \
      --spring.datasource.hikari.initialization-fail-timeout=-1 \
      --spring.datasource.hikari.connection-timeout=250 \
      --spring.temporal.start-workers=false \
      --spring.temporal.connection.target=127.0.0.1:7233 \
      --spring.temporal.namespace=default \
      --spring.ai.model.chat=openai \
      --spring.ai.openai.api-key=aot-train \
      --spring.security.oauth2.client.registration.google.client-id=aot-train \
      --spring.security.oauth2.client.registration.google.client-secret=aot-train \
      "--app.credentials.encryption-key=${TINK_JSON}" \
      --app.tmdb.api-key=aot-train \
      --app.fanart.api-key=aot-train \
      --app.schema-verification.enabled=false \
      --management.tracing.export.enabled=false \
      --management.opentelemetry.tracing.export.otlp.enabled=false

FROM eclipse-temurin:25-jre-noble
ARG SPRING_PROFILES_ACTIVE=gcp
ARG JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError"
ARG GIT_SHA=dev
ARG BUILD_ID=local
ARG SOURCE_URL=https://github.com/da25/vault

LABEL org.opencontainers.image.revision=${GIT_SHA} \
      org.opencontainers.image.source=${SOURCE_URL} \
      dev.vault.build.id=${BUILD_ID}

RUN useradd --uid 10001 --create-home appuser
WORKDIR /app

COPY --from=extract --chown=appuser:appuser /app/lib /app/lib
COPY --from=extract --chown=appuser:appuser /app/app.jar /app/app.jar
COPY --from=extract --chown=appuser:appuser /app/app.aot /app/app.aot

USER appuser
ENV PORT=8080 \
    SPRING_PROFILES_ACTIVE=${SPRING_PROFILES_ACTIVE} \
    JAVA_TOOL_OPTIONS=${JAVA_TOOL_OPTIONS} \
    APP_BUILD_SHA=${GIT_SHA} \
    APP_BUILD_ID=${BUILD_ID}

EXPOSE 8080
ENTRYPOINT ["java", "-XX:AOTCache=/app/app.aot", "-jar", "/app/app.jar"]
