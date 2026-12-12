package ua.diploma.survivors.protocol.transport;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Штучно «псує» мережу: затримка, джитер, втрати, дублікати (ADR-009).
 *
 * <p>Ставиться між сокетом і рештою коду — на вхідні й вихідні пакети. Так можна
 * повторювано відтворити 100 мс і 5 % втрат на одному ноутбуці під Windows, де немає
 * {@code tc netem}. Перестановка пакетів з'являється сама собою: з джитером кожен пакет
 * отримує свою затримку, і пізніший може обігнати раніший.
 *
 * <p>Про потоки: якщо затримка вимкнена, пакет передається далі одразу в потоці, що викликав
 * {@link #process}. Якщо ввімкнена — <b>усі</b> пакети (навіть з нульовою випадковою затримкою)
 * доставляє один службовий потік. Отже, споживач завжди викликається з одного потоку
 * і може не думати про синхронізацію.
 *
 * <p>Seed робить послідовність «пощастило/не пощастило» відтворюваною, хоча точний розклад
 * доставки ще залежить від планувальника ОС — для експериментів цього достатньо.
 */
public final class NetworkConditioner implements AutoCloseable {

    /**
     * @param latencyMillis      затримка в ОДИН бік (RTT ≈ подвоєна, якщо емулювати обидва боки)
     * @param jitterMillis       випадкове відхилення ± від затримки
     * @param lossPercent        ймовірність втратити пакет, 0..100
     * @param duplicatePercent   ймовірність доставити пакет двічі, 0..100
     */
    public record Settings(int latencyMillis, int jitterMillis, double lossPercent, double duplicatePercent, long seed) {

        public static final Settings NONE = new Settings(0, 0, 0, 0, 1);

        public Settings {
            // Джитер більший за затримку означав би «від'ємну» затримку — такого не буває.
            if (latencyMillis < 0 || jitterMillis < 0 || jitterMillis > latencyMillis) {
                throw new IllegalArgumentException("latency/jitter must be >= 0 and jitter <= latency");
            }
            if (lossPercent < 0 || lossPercent > 100 || duplicatePercent < 0 || duplicatePercent > 100) {
                throw new IllegalArgumentException("percentages must be in [0, 100]");
            }
        }

        boolean delays() {
            return latencyMillis > 0 || jitterMillis > 0;
        }

        boolean isActive() {
            return delays() || lossPercent > 0 || duplicatePercent > 0;
        }
    }

    /** Куди передати пакет, який «вижив». Буфер можна читати лише всередині виклику. */
    @FunctionalInterface
    public interface PacketSink {
        void accept(byte[] data, int offset, int length);
    }

    private final Settings settings;
    private final Random random;
    private final ScheduledExecutorService scheduler;
    private long dropped;
    private long duplicated;

    public NetworkConditioner(Settings settings, String threadName) {
        this.settings = settings;
        this.random = new Random(settings.seed());
        this.scheduler = settings.delays()
                ? Executors.newSingleThreadScheduledExecutor(r -> Thread.ofPlatform().name(threadName).daemon(true).unstarted(r))
                : null;
    }

    public Settings settings() {
        return settings;
    }

    public void process(byte[] data, int offset, int length, PacketSink sink) {
        if (!settings.isActive()) {
            sink.accept(data, offset, length);
            return;
        }
        if (chance(settings.lossPercent())) {
            dropped++;
            return;
        }
        int copies = 1;
        if (chance(settings.duplicatePercent())) {
            duplicated++;
            copies = 2;
        }
        for (int i = 0; i < copies; i++) {
            deliver(data, offset, length, sink);
        }
    }

    private void deliver(byte[] data, int offset, int length, PacketSink sink) {
        if (scheduler == null) {
            sink.accept(data, offset, length);
            return;
        }
        // Викликач перевикористає свій буфер, тож для відкладеної доставки потрібна копія.
        byte[] copy = Arrays.copyOfRange(data, offset, offset + length);
        long delay = settings.latencyMillis();
        if (settings.jitterMillis() > 0) {
            delay += randomBetween(-settings.jitterMillis(), settings.jitterMillis());
        }
        try {
            scheduler.schedule(() -> sink.accept(copy, 0, copy.length), Math.max(0, delay), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Кондиціонер уже закрито — пакети «в дорозі» просто зникають, як і в реальній мережі.
        }
    }

    private boolean chance(double percent) {
        if (percent <= 0) {
            return false;
        }
        synchronized (random) {
            return random.nextDouble() * 100 < percent;
        }
    }

    private int randomBetween(int min, int max) {
        synchronized (random) {
            return min + random.nextInt(max - min + 1);
        }
    }

    public long dropped() {
        return dropped;
    }

    public long duplicated() {
        return duplicated;
    }

    @Override
    public void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}
