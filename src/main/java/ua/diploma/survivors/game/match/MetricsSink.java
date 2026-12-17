package ua.diploma.survivors.game.match;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Записує метрики у CSV в окремому потоці.
 *
 * <p>Ігровий цикл не повинен чекати на диск: він лише кидає готовий рядок у чергу
 * ({@link #record}) і йде далі. Пише на диск окремий потік {@code metrics-writer}.
 *
 * <p>Формат — «довгий» (один рядок = одне значення): {@code match_id,t_s,metric,value}.
 * Так зручніше аналізувати в pandas і можна додавати нові метрики, не ламаючи старі скрипти.
 * Один файл на запуск сервера: {@code metrics/server-YYYYMMDD-HHMMSS.csv}.
 */
public final class MetricsSink implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(MetricsSink.class);
    /** Якщо диск не встигає — краще загубити метрики, ніж з'їсти всю пам'ять. */
    private static final int QUEUE_LIMIT = 100_000;
    private static final String POISON = "";

    private final BlockingQueue<String> queue;
    private final Thread writerThread;
    private final Path file;

    private MetricsSink(Path file) {
        this.file = file;
        this.queue = file == null ? null : new LinkedBlockingQueue<>(QUEUE_LIMIT);
        this.writerThread = file == null ? null
                : Thread.ofPlatform().name("metrics-writer").daemon(true).unstarted(this::writeLoop);
    }

    /** Порожня реалізація, коли метрики вимкнені в конфігу. */
    public static MetricsSink disabled() {
        return new MetricsSink(null);
    }

    public static MetricsSink toDirectory(Path directory) throws IOException {
        Files.createDirectories(directory);
        String name = "server-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".csv";
        MetricsSink sink = new MetricsSink(directory.resolve(name));
        sink.writerThread.start();
        return sink;
    }

    public boolean enabled() {
        return file != null;
    }

    public Path file() {
        return file;
    }

    public void record(String matchId, double timeSeconds, String metric, double value) {
        if (queue == null) {
            return;
        }
        // Locale.ROOT — щоб десятковий роздільник завжди був крапкою, а не комою (українська локаль!).
        queue.offer(String.format(Locale.ROOT, "%s,%.3f,%s,%.3f", matchId, timeSeconds, metric, value));
    }

    private void writeLoop() {
        try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            out.write("match_id,t_s,metric,value");
            out.newLine();
            long lastFlush = System.nanoTime();
            while (true) {
                String line = queue.poll(1, TimeUnit.SECONDS);
                // Раз на секунду — на диск: файл можна читати «наживо», а якщо процес уб'ють
                // (експерименти зупиняють сервер саме так), пропаде щонайбільше остання секунда.
                if (line == null || System.nanoTime() - lastFlush > 1_000_000_000L) {
                    out.flush();
                    lastFlush = System.nanoTime();
                }
                if (line == null) {
                    continue;
                }
                if (line == POISON) {
                    break;
                }
                out.write(line);
                out.newLine();
            }
        } catch (IOException e) {
            log.error("Metrics writer failed, metrics are no longer recorded", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        if (writerThread == null) {
            return;
        }
        queue.offer(POISON);
        try {
            writerThread.join(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
