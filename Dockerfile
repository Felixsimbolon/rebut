# syntax=docker/dockerfile:1
# One Dockerfile for every service. docker-compose.yml picks the module with the SERVICE build arg.

FROM eclipse-temurin:25-jdk AS build
# Without unzip, mvnw fetches the .tar.gz instead, which fails the pinned SHA-256 of the .zip.
# Without curl, mvnw downloads Maven with a small Java program that Maven Central answered with 429 on CI runners;
# .curlrc makes curl retry those answers and dropped connections.
RUN apt-get update \
    && apt-get install -y --no-install-recommends unzip curl \
    && rm -rf /var/lib/apt/lists/* \
    && printf 'retry = 5\nretry-delay = 10\nretry-all-errors\n' > /root/.curlrc
WORKDIR /src
COPY . .
ARG SERVICE
# The cache mount keeps downloaded dependencies between builds; "locked" stops parallel builds corrupting it.
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    ./mvnw -B -q -pl ${SERVICE} -am package -DskipTests

FROM eclipse-temurin:25-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
RUN groupadd --system app && useradd --system --gid app app
USER app
ARG SERVICE
COPY --from=build /src/${SERVICE}/target/${SERVICE}.jar /app/app.jar
# A variable, because a flag in JAVA_TOOL_OPTIONS would lose to the one on this command line.
ENV MAX_RAM_PERCENTAGE=75
ENTRYPOINT ["sh", "-c", "exec java -XX:MaxRAMPercentage=${MAX_RAM_PERCENTAGE} -jar /app/app.jar"]
