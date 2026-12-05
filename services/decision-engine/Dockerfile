# syntax=docker/dockerfile:1

# Build stage: the engine has no runtime dependencies, only JUnit for tests (run in CI).
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml ./
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests package

# Runtime stage: JRE only, unprivileged user. /data holds the snapshot and run outputs,
# shared with sync-worker, which reads the audience files from it.
FROM eclipse-temurin:17-jre
WORKDIR /app
RUN groupadd --gid 10001 app \
    && useradd --no-log-init --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app \
    && mkdir -p /data/runs \
    && chown -R 10001:10001 /data \
    && command -v wget
COPY --from=build /src/target/decision-engine.jar /app/decision-engine.jar
USER 10001:10001
EXPOSE 8083
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=5 \
    CMD ["wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8083/healthz"]
ENTRYPOINT ["java", "-jar", "/app/decision-engine.jar"]
CMD ["worker", "--offer-service", "http://offer-service:8080", "--snapshot", "/data/snapshot/customers.csv.gz", \
     "--runs-dir", "/data/runs", "--generate-customers", "200000"]
