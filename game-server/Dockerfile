# syntax=docker/dockerfile:1
# Збирається з кореня репозиторію: docker build -f game-server/Dockerfile .
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
# sharing=locked: backend і game-server збираються паралельно і не повинні ділити Gradle-кеш одночасно.
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    chmod +x gradlew && ./gradlew --no-daemon --console=plain :game-server:installDist -x test

FROM eclipse-temurin:25-jre
RUN useradd --system --create-home --uid 10001 survivors
WORKDIR /app
COPY --from=build /src/game-server/build/install/game-server/ /app/
COPY game-server/config/server.yaml /app/config/server.yaml
# Папки для CSV з метриками і недоставлених звітів; ключі не копіюються в образ — їх монтує docker-compose.
RUN mkdir -p /app/metrics /app/pending-results && chown survivors /app/metrics /app/pending-results
USER survivors
ENV SURVIVORS_CONFIG=/app/config/server.yaml
EXPOSE 7777/udp 8081/tcp
# Без curl в образі: простий HTTP-запит через bash /dev/tcp.
HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=3 \
    CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8081 && printf "GET /health HTTP/1.0\r\n\r\n" >&3 && grep -q "\"UP\"" <&3'
ENTRYPOINT ["/app/bin/game-server"]
