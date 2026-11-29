# The jar is architecture-independent (SQLite/Jansi natives for every platform are bundled),
# so compile once on the build host and materialise only the runtime image per target arch.
# Without --platform=$BUILDPLATFORM, buildx runs Gradle/npm a second time under QEMU for arm64.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app

# Gradle wrapper + build files
COPY gradlew ./
COPY gradle ./gradle
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
RUN chmod +x gradlew

# Pre-fetch JVM dependencies (cached layer)
RUN ./gradlew dependencies --no-daemon -q || true

# Node + frontend dependencies (cached layer). Run the Gradle task (not plain npm ci) so
# node_modules is recorded as up to date; the later shadowJar must not reinstall it.
RUN apk add --no-cache nodejs npm
COPY frontend/package.json frontend/package-lock.json ./frontend/
RUN ./gradlew frontendInstall --no-daemon

# Application sources; processResources builds the Vite bundle before shadowJar.
COPY . .
RUN ./gradlew shadowJar --no-daemon

FROM eclipse-temurin:21-jre-alpine

# Release tag injected by scripts/release.sh; metadata only.
ARG APP_VERSION=dev
LABEL org.opencontainers.image.title="Hamilcar" \
      org.opencontainers.image.source="https://github.com/tom2124/hamilcar" \
      org.opencontainers.image.version="${APP_VERSION}"

ENV HAMILCAR_DATA_DIR=/opt/hamilcar/data \
    HAMILCAR_WEB_PORT=8080 \
    HAMILCAR_SERVER_PORT=4840

RUN addgroup -S hamilcar && adduser -S -G hamilcar hamilcar \
    && mkdir -p /opt/hamilcar/data \
    && chown -R hamilcar:hamilcar /opt/hamilcar

USER hamilcar

COPY --from=build --chown=hamilcar:hamilcar /app/build/libs/hamilcar.jar /opt/hamilcar/hamilcar.jar

EXPOSE 8080 4840
VOLUME ["/opt/hamilcar/data"]

ENTRYPOINT ["java", "-jar", "/opt/hamilcar/hamilcar.jar"]