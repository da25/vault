# Slim Java 25 runtime image for Cloud Run Service (API) and Cloud Run Worker Pool (Temporal Workers).
# Build the Spring Boot fat JAR first:
#   ./gradlew :app:bootJar
# Then build the image:
#   docker build -t us-west1-docker.pkg.dev/gen-lang-client-0340302336/media-library/app:latest .
FROM eclipse-temurin:25-jre-noble

RUN useradd --system --uid 10001 --create-home appuser
WORKDIR /app

COPY --chown=appuser:appuser app/build/libs/*.jar /app/app.jar

USER appuser
ENV PORT=8080 \
    SPRING_PROFILES_ACTIVE=gcp \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+UseZGC"

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
