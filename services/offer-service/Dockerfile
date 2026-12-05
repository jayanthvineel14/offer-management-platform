# syntax=docker/dockerfile:1

# Build stage: same Maven and JDK major versions as the CI java job.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml ./
COPY src ./src
# Tests run in CI (mvn -B verify); the image build only packages the jar.
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests package

# Runtime stage: JRE only, unprivileged user.
FROM eclipse-temurin:17-jre
WORKDIR /app
# The healthcheck uses wget from the base image; fail the build early if it is ever missing.
RUN groupadd --gid 10001 app \
    && useradd --no-log-init --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app \
    && command -v wget
COPY --from=build /src/target/offer-service.jar /app/offer-service.jar
USER 10001:10001
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=5 \
    CMD ["wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8080/actuator/health"]
ENTRYPOINT ["java", "-jar", "/app/offer-service.jar"]
