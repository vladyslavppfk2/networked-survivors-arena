# syntax=docker/dockerfile:1
# Збирається з кореня репозиторію: docker build -f backend/Dockerfile .
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
# sharing=locked: backend і game-server збираються паралельно і не повинні ділити Gradle-кеш одночасно.
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    chmod +x gradlew && ./gradlew --no-daemon --console=plain :backend:bootJar -x test

FROM eclipse-temurin:25-jre
RUN useradd --system --create-home --uid 10001 survivors
WORKDIR /app
COPY --from=build /src/backend/build/libs/backend.jar /app/backend.jar
USER survivors
EXPOSE 8080/tcp
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=3 \
    CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 && printf "GET /actuator/health HTTP/1.0\r\n\r\n" >&3 && grep -q "\"UP\"" <&3'
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/backend.jar"]
