# syntax=docker/dockerfile:1.7
# STRATUM backend: built from source with Maven, run as a non-root user on a JRE-only image.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests \
 && cp target/stratum-backend-*.jar /tmp/app.jar

# Spring Boot layers: dependencies change rarely, application classes often, so rebuilds reuse most of the image.
FROM eclipse-temurin:21-jre-alpine AS layers
WORKDIR /layers
COPY --from=build /tmp/app.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S -g 10001 stratum && adduser -S -u 10001 -G stratum stratum
WORKDIR /app
COPY --from=layers /layers/extracted/dependencies/ ./
COPY --from=layers /layers/extracted/spring-boot-loader/ ./
COPY --from=layers /layers/extracted/snapshot-dependencies/ ./
COPY --from=layers /layers/extracted/application/ ./
USER 10001
# 8080: API. 9091: actuator (health probes, /actuator/prometheus) in the prod profile; keep it off public networks.
EXPOSE 8080 9091
ENV SPRING_PROFILES_ACTIVE=prod \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=6 \
  CMD wget -qO- http://127.0.0.1:${STRATUM_MANAGEMENT_PORT:-9091}/actuator/health/readiness >/dev/null || exit 1
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
