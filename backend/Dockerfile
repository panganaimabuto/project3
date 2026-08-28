# syntax=docker/dockerfile:1
# ---- build ----------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
# Dependencies first so a source-only change reuses the cached layer.
COPY pom.xml .
# A BuildKit cache mount keeps the Maven repository between builds. Without it a
# reviewer's first build re-downloads the whole Spring dependency tree, which on
# a slow connection is the difference between two minutes and twenty.
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

# ---- run ------------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# UTC everywhere. A container's local timezone must never influence scheduling.
ENV TZ=UTC
ENV JAVA_TOOL_OPTIONS="-Duser.timezone=UTC -XX:MaxRAMPercentage=75"

RUN addgroup -S app && adduser -S -G app app
COPY --from=build /build/target/scheduler-*.jar app.jar
USER app

EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --start-period=40s --retries=6 \
  CMD wget -qO- http://localhost:8080/actuator/health/readiness | grep -q UP || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
