# Multi-stage Java 25 runtime image for Cloud Run Service (API) and Cloud Run Worker Pool (Temporal Workers).
# Extracts Spring Boot fat JAR into separate lib/ (cached) and app.jar layers for fast deploys and cold starts.
FROM eclipse-temurin:25-jre-noble AS extract
WORKDIR /extract
COPY app/build/libs/*.jar /extract/fat.jar
RUN java -Djarmode=tools -jar /extract/fat.jar extract --destination /extract/out

FROM eclipse-temurin:25-jre-noble
ARG SPRING_PROFILES_ACTIVE=gcp
ARG JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError"

RUN useradd --uid 10001 --create-home appuser
WORKDIR /app

COPY --from=extract --chown=appuser:appuser /extract/out/lib /app/lib
COPY --from=extract --chown=appuser:appuser /extract/out/fat.jar /app/app.jar

USER appuser
ENV PORT=8080 \
    SPRING_PROFILES_ACTIVE=${SPRING_PROFILES_ACTIVE} \
    JAVA_TOOL_OPTIONS=${JAVA_TOOL_OPTIONS}

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
