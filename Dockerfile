# syntax=docker/dockerfile:1
# Один файл на два образи: docker build --target game-server .  або  --target backend .
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
# sharing=locked: паралельні збірки не повинні ділити Gradle-кеш одночасно.
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    chmod +x gradlew && ./gradlew --no-daemon --console=plain collectJars

FROM eclipse-temurin:25-jre AS runtime
RUN useradd --system --create-home --uid 10001 survivors
WORKDIR /app
COPY --from=build /src/build/app/ /app/lib/
# Папки для CSV з метриками і недоставлених звітів; ключі не копіюються в образ — їх монтує docker-compose.
RUN mkdir -p /app/metrics /app/pending-results && chown survivors /app/metrics /app/pending-results
USER survivors

FROM runtime AS game-server
COPY config/server.yaml /app/config/server.yaml
EXPOSE 7777/udp 8081/tcp
# Без curl в образі: простий HTTP-запит через bash /dev/tcp.
HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=3 \
    CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8081 && printf "GET /health HTTP/1.0\r\n\r\n" >&3 && grep -q "\"UP\"" <&3'
ENTRYPOINT ["java", "-XX:+UseG1GC", "-Xms512m", "-Xmx1g", "-cp", "/app/lib/*", "ua.diploma.survivors.game.Main", "--config", "/app/config/server.yaml"]

FROM runtime AS backend
EXPOSE 8080/tcp
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=3 \
    CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 && printf "GET /actuator/health HTTP/1.0\r\n\r\n" >&3 && grep -q "\"UP\"" <&3'
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-cp", "/app/lib/*", "ua.diploma.survivors.backend.BackendApplication"]
