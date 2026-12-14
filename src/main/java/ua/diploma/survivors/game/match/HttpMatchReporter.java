package ua.diploma.survivors.game.match;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;
import ua.diploma.survivors.protocol.message.GameplayMessages.PlayerResult;

/**
 * Надсилає звіти в backend (GAME_SERVER.md §8).
 *
 * <p>Звіт спершу записується у файл і лише потім надсилається; файл зникає, коли backend відповів.
 * Тому результат переживе і недоступний backend, і перезапуск самого game server-а: усе, що
 * лишилось у папці, періодично надсилається знову. Повтори безпечні — backend розпізнає їх.
 */
public final class HttpMatchReporter implements MatchReporter {

    private static final Logger log = LoggerFactory.getLogger(HttpMatchReporter.class);

    private static final int ATTEMPTS = 5;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration RESEND_INTERVAL = Duration.ofMinutes(1);
    private static final int CLOSE_TIMEOUT_SECONDS = 5;

    private enum Delivery { ACCEPTED, REFUSED, UNAVAILABLE }

    private final URI baseUrl;
    private final String authorization;
    private final Path pendingDir;
    private final Duration firstRetryDelay;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    /** Матчі, чиї звіти надсилаються просто зараз, — щоб періодичний обхід папки не взяв їх удруге. */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    public HttpMatchReporter(String baseUrl, String secret, Path pendingDir) throws IOException {
        this(baseUrl, secret, pendingDir, Duration.ofSeconds(1));
    }

    HttpMatchReporter(String baseUrl, String secret, Path pendingDir, Duration firstRetryDelay) throws IOException {
        this.baseUrl = URI.create(baseUrl.endsWith("/") ? baseUrl : baseUrl + "/");
        this.authorization = "Bearer " + secret;
        this.pendingDir = Files.createDirectories(pendingDir);
        this.firstRetryDelay = firstRetryDelay;
        executor.execute(this::resendLoop);
    }

    @Override
    public void matchStarted(UUID matchId) {
        // Без файлу і без повторів на диску: це лише статус, звіт про результат дійде й без нього.
        executor.execute(() -> sendWithRetry(matchId + "/started", ""));
    }

    @Override
    public void matchEnded(UUID matchId, List<UUID> roster, MatchEnd result) {
        String json = toJson(roster, result);
        // Відмічаємо ще в потоці матчу: close() одразу після цього має побачити звіт і дочекатися його.
        if (!inFlight.add(matchId.toString())) {
            return;
        }
        executor.execute(() -> {
            Path file = pendingDir.resolve(matchId + ".json");
            try {
                // Після завершення матчу гравець міг зайти зі старим квитком, і той самий матч
                // «відкрився» ще раз. Справжній результат — перший, його не перезаписуємо.
                if (Files.notExists(file)) {
                    save(file, json);
                    deliver(matchId.toString(), file, json);
                }
            } finally {
                inFlight.remove(matchId.toString());
            }
        });
    }

    private void save(Path file, String json) {
        try {
            // Через тимчасовий файл: після збою живлення не лишиться половини звіту з іменем цілого.
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, json);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log.error("Cannot save match report {}, trying to send it anyway", file, e);
        }
    }

    private void deliver(String matchId, Path file, String json) {
        Delivery delivery = sendWithRetry(matchId + "/result", json);
        switch (delivery) {
            case ACCEPTED -> log.info("Match {}: result saved by backend", matchId);
            case REFUSED -> log.warn("Match {}: backend refused the result, report dropped: {}", matchId, json);
            case UNAVAILABLE -> {
                log.warn("Match {}: backend is unavailable, report is kept in {}", matchId, file);
                return;
            }
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Cannot delete sent report {}", file, e);
        }
    }

    private void resendLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            resendPending();
            try {
                Thread.sleep(RESEND_INTERVAL);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void resendPending() {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(pendingDir, "*.json")) {
            for (Path file : files) {
                String matchId = file.getFileName().toString().replace(".json", "");
                if (!inFlight.add(matchId)) {
                    continue;
                }
                try {
                    if (Files.exists(file)) { // міг щойно піти звичайним шляхом
                        deliver(matchId, file, Files.readString(file));
                    }
                } finally {
                    inFlight.remove(matchId);
                }
            }
        } catch (IOException e) {
            log.warn("Cannot read pending reports in {}", pendingDir, e);
        }
    }

    /** До {@value #ATTEMPTS} спроб із паузами 1, 2, 4, 8 с. */
    private Delivery sendWithRetry(String path, String json) {
        Duration delay = firstRetryDelay;
        for (int attempt = 1; ; attempt++) {
            try {
                Delivery delivery = send(path, json);
                if (delivery != Delivery.UNAVAILABLE || attempt == ATTEMPTS) {
                    return delivery;
                }
                Thread.sleep(delay);
                delay = delay.multipliedBy(2);
            } catch (InterruptedException shutdown) {
                Thread.currentThread().interrupt();
                return Delivery.UNAVAILABLE;
            }
        }
    }

    private Delivery send(String path, String json) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(baseUrl.resolve("internal/matches/" + path))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", authorization)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status / 100 == 2) {
                return Delivery.ACCEPTED;
            }
            log.warn("Backend answered {} to {}: {}", status, path, response.body());
            return switch (status) {
                // Матчу немає (dev-токен), він уже закритий або звіт не пройшов перевірку: повтор не допоможе.
                case 400, 404, 409, 422 -> Delivery.REFUSED;
                // Решта — збій backend-а або неправильний секрет: полагодять, і звіт знадобиться.
                default -> Delivery.UNAVAILABLE;
            };
        } catch (IOException e) {
            log.debug("Backend is unreachable: {}", e.toString());
            return Delivery.UNAVAILABLE;
        }
    }

    /** Чекає на звіти в дорозі, але недовго: що не встигло — лежить у файлах до наступного запуску. */
    @Override
    public void close() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(CLOSE_TIMEOUT_SECONDS);
        executor.shutdown();
        try {
            // Цикл resendLoop сам не завершиться, тому чекаємо не на весь executor, а на надсилання.
            while (!inFlight.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            executor.shutdownNow();
            executor.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        http.shutdownNow();
    }

    /** JSON збираємо вручну: тут лише числа, UUID та enum — екранувати нічого, а бібліотека не потрібна. */
    static String toJson(List<UUID> roster, MatchEnd result) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"outcome\":\"").append(result.outcome())
                .append("\",\"wavesReached\":").append(result.wavesReached())
                .append(",\"durationMs\":").append(result.durationMillis())
                .append(",\"totalEnemiesKilled\":").append(result.totalEnemiesKilled())
                .append(",\"totalEnemiesSpawned\":").append(result.totalEnemiesSpawned())
                .append(",\"chestGold\":").append(result.chestGold())
                .append(",\"participants\":[");
        String separator = "";
        for (PlayerResult p : result.players()) {
            sb.append(separator)
                    .append("{\"userId\":\"").append(roster.get(p.clientIndex()))
                    .append("\",\"kills\":").append(p.kills())
                    .append(",\"damageDealt\":").append(p.damageDealt())
                    .append(",\"damageReceived\":").append(p.damageReceived())
                    .append(",\"experienceGained\":").append(p.experienceGained())
                    .append(",\"survivalTimeMs\":").append(p.survivalTimeMillis())
                    .append(",\"finalStatus\":\"").append(p.finalStatus()).append("\"}");
            separator = ",";
        }
        return sb.append("]}").toString();
    }
}
