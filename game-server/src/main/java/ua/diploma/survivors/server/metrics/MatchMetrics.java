package ua.diploma.survivors.server.metrics;

import java.util.Arrays;

/**
 * Лічильники одного матчу за поточну секунду. Раз на секунду зводяться в рядки CSV.
 *
 * <p>Живе в потоці матчу, тож жодної синхронізації. Масив тривалостей тіків виділено
 * один раз — у гарячому циклі нічого не алокуємо.
 *
 * <p>Перелік метрик і їх сенс — PERFORMANCE.md §4.
 */
public final class MatchMetrics {

    private final String matchId;
    private final MetricsSink sink;
    private final long startNanos;

    private final long[] tickDurations = new long[512];
    private int tickCount;
    private long ticksDropped;
    private long bytesOut;
    private long bytesIn;
    private long packetsOut;
    private long packetsIn;
    private long packetsRejected;
    private long snapshots;
    private long snapshotBytes;
    private long snapshotFragments;
    private long windowStartNanos;

    public MatchMetrics(String matchId, MetricsSink sink, long nowNanos) {
        this.matchId = matchId;
        this.sink = sink;
        this.startNanos = nowNanos;
        this.windowStartNanos = nowNanos;
    }

    public void onTick(long durationNanos) {
        if (tickCount < tickDurations.length) {
            tickDurations[tickCount] = durationNanos;
        }
        tickCount++;
    }

    public void onTicksDropped(long count) {
        ticksDropped += count;
    }

    public void onPacketOut(int bytes) {
        packetsOut++;
        bytesOut += bytes;
    }

    public void onPacketIn(int bytes) {
        packetsIn++;
        bytesIn += bytes;
    }

    public void onPacketRejected() {
        packetsRejected++;
    }

    /** Один снапшот одному клієнту: розмір до розбиття і на скільки пакетів його розрізали. */
    public void onSnapshot(int bytes, int fragments) {
        snapshots++;
        snapshotBytes += bytes;
        snapshotFragments += fragments;
    }

    /** Чи минула секунда — тоді матч додасть свої метрики й викличе {@link #flush}. */
    public boolean windowElapsed(long nowNanos) {
        return nowNanos - windowStartNanos >= 1_000_000_000L;
    }

    /**
     * Скидає агрегати за секунду. Метрики, які знає лише матч (кількість гравців, RTT),
     * передаються параметрами.
     */
    public void flush(long nowNanos, int clients, double meanRttMillis, double lossPercent,
                      int enemies, int projectiles) {
        double t = (nowNanos - startNanos) / 1e9;
        int samples = Math.min(tickCount, tickDurations.length);
        if (samples > 0) {
            long[] sorted = Arrays.copyOf(tickDurations, samples);
            Arrays.sort(sorted);
            long sum = 0;
            for (long d : sorted) {
                sum += d;
            }
            record(t, "tick_count", tickCount);
            record(t, "tick_mean_us", sum / (double) samples / 1_000);
            record(t, "tick_p95_us", sorted[(int) Math.min(samples - 1, Math.ceil(samples * 0.95) - 1)] / 1_000.0);
            record(t, "tick_max_us", sorted[samples - 1] / 1_000.0);
        }
        record(t, "ticks_dropped", ticksDropped);
        record(t, "bytes_out", bytesOut);
        record(t, "bytes_in", bytesIn);
        record(t, "packets_out", packetsOut);
        record(t, "packets_in", packetsIn);
        record(t, "packets_rejected", packetsRejected);
        record(t, "clients", clients);
        record(t, "rtt_mean_ms", meanRttMillis);
        record(t, "packet_loss_out_pct", lossPercent);
        record(t, "enemies", enemies);
        record(t, "projectiles", projectiles);
        if (snapshots > 0) {
            record(t, "snapshot_bytes_mean", snapshotBytes / (double) snapshots);
            record(t, "snapshot_packets_mean", snapshotFragments / (double) snapshots);
        }

        tickCount = 0;
        ticksDropped = 0;
        bytesOut = bytesIn = packetsOut = packetsIn = packetsRejected = 0;
        snapshots = snapshotBytes = snapshotFragments = 0;
        windowStartNanos = nowNanos;
    }

    private void record(double t, String metric, double value) {
        sink.record(matchId, t, metric, value);
    }
}
