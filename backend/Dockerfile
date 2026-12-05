# NetGuardian Java services — one image per service, built from the shared Maven reactor.
#   docker build --build-arg SERVICE=auth-service -t netguardian-auth-service backend
# The build stage does not depend on SERVICE, so all seven images reuse one cached reactor build.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
# Dependencies live in a BuildKit cache mount, so rebuilding after a source change does not re-download them.
COPY . .
# Tests run in CI / `./mvnw verify` (they need Docker for Testcontainers); the image build only packages.
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

FROM eclipse-temurin:17-jre-jammy AS runtime
ARG SERVICE
RUN test -n "$SERVICE" || (echo "build-arg SERVICE is required" && exit 1) \
 && apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 --no-create-home netguardian
WORKDIR /app
COPY --from=build /src/${SERVICE}/target/app.jar app.jar
USER netguardian
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
# PORT is set per service by compose; the health check reads the same variable.
HEALTHCHECK --interval=15s --timeout=3s --start-period=60s --retries=5 \
  CMD curl -fsS "http://127.0.0.1:${PORT}/actuator/health" > /dev/null || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
