package ua.diploma.survivors.game.match;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import ua.diploma.survivors.protocol.message.GameplayMessages.FinalStatus;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;
import ua.diploma.survivors.protocol.message.GameplayMessages.Outcome;
import ua.diploma.survivors.protocol.message.GameplayMessages.PlayerResult;

@Timeout(30)
class HttpMatchReporterTest {

    private static final UUID MATCH = new UUID(1, 1);
    private static final List<UUID> ROSTER = List.of(new UUID(0, 1), new UUID(0, 2));
    /** Перший з ростера так і не зайшов, тож у результаті лише другий. */
    private static final MatchEnd RESULT = new MatchEnd(Outcome.DEFEAT, 2, 61_000, 7, 12, 85,
            List.of(new PlayerResult(1, 7, 900, 100, 30, 3, 60_000, FinalStatus.DIED)));

    private record Call(String path, String authorization, String body) {
    }

    @TempDir
    Path pending;

    private HttpServer backend;
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final AtomicInteger failuresLeft = new AtomicInteger();
    private volatile int status = 200;

    @BeforeEach
    void startFakeBackend() throws IOException {
        backend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        backend.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            calls.add(new Call(exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"), body));
            exchange.sendResponseHeaders(failuresLeft.getAndDecrement() > 0 ? 503 : status, -1);
            exchange.close();
        });
        backend.start();
    }

    @AfterEach
    void stopFakeBackend() {
        backend.stop(0);
    }

    @Test
    void reportIsSentWithSecretAndRealUserIds() throws Exception {
        try (HttpMatchReporter reporter = reporter()) {
            reporter.matchStarted(MATCH);
            reporter.matchEnded(MATCH, ROSTER, RESULT);
            await(() -> calls.size() == 2 && pendingFiles() == 0);
        }

        assertThat(calls).extracting(Call::path).containsExactlyInAnyOrder(
                "/internal/matches/" + MATCH + "/started", "/internal/matches/" + MATCH + "/result");
        assertThat(calls).allSatisfy(c -> assertThat(c.authorization()).isEqualTo("Bearer secret"));
        assertThat(resultCalls().getFirst().body()).isEqualTo("""
                {"outcome":"DEFEAT","wavesReached":2,"durationMs":61000,"totalEnemiesKilled":7,\
                "totalEnemiesSpawned":12,"chestGold":85,"participants":[{"userId":"00000000-0000-0000-0000-000000000002",\
                "kills":7,"damageDealt":900,"damageReceived":100,"experienceGained":30,"survivalTimeMs":60000,\
                "finalStatus":"DIED"}]}""");
    }

    @Test
    void temporaryFailureIsRetried() throws Exception {
        failuresLeft.set(3);
        try (HttpMatchReporter reporter = reporter()) {
            reporter.matchEnded(MATCH, ROSTER, RESULT);
            await(() -> calls.size() == 4 && pendingFiles() == 0);
        }
    }

    @Test
    void undeliveredReportSurvivesRestart() throws Exception {
        failuresLeft.set(5);
        try (HttpMatchReporter reporter = reporter()) {
            reporter.matchEnded(MATCH, ROSTER, RESULT);
            await(() -> calls.size() == 5);
        }
        assertThat(pendingFiles()).isEqualTo(1);

        try (HttpMatchReporter restarted = reporter()) {
            await(() -> calls.size() == 6 && pendingFiles() == 0);
        }
        assertThat(resultCalls().getLast().body()).isEqualTo(resultCalls().getFirst().body());
    }

    @Test
    void closingRightAfterTheMatchDoesNotLoseTheReport() {
        HttpMatchReporter reporter = reporter();
        reporter.matchEnded(MATCH, ROSTER, RESULT);
        reporter.close();

        assertThat(calls).hasSize(1);
    }

    @Test
    void refusedReportIsNotRepeated() throws Exception {
        status = 404;
        try (HttpMatchReporter reporter = reporter()) {
            reporter.matchEnded(MATCH, ROSTER, RESULT);
            await(() -> calls.size() == 1 && pendingFiles() == 0);
        }
        assertThat(calls).hasSize(1);
    }

    private HttpMatchReporter reporter() {
        try {
            return new HttpMatchReporter("http://127.0.0.1:" + backend.getAddress().getPort(), "secret", pending,
                    Duration.ofMillis(10));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private List<Call> resultCalls() {
        return calls.stream().filter(c -> c.path().endsWith("/result")).toList();
    }

    private long pendingFiles() {
        try (var files = Files.list(pending)) {
            return files.count();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("timed out").isLessThan(deadline);
            Thread.sleep(10);
        }
    }
}
