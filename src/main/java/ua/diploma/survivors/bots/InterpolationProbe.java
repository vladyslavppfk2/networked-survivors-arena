package ua.diploma.survivors.bots;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import ua.diploma.survivors.protocol.message.SnapshotMessage;

/**
 * Записує для експериментів, що бот отримав і що показав би клієнт на екрані (docs/EXPERIMENTS.md, Q2).
 *
 * <p>Кожен бот пише всі отримані позиції гравців ({@code snapshots.csv}). Бот з поганою мережею
 * додатково 10 разів на секунду «малює кадр» ({@code frames.csv}): так само, як Unity-клієнт,
 * показує інших гравців із затримкою інтерполяції в кілька інтервалів снапшота. Затримок
 * перевіряється одразу кілька, на тих самих даних: так порівняння чесне.
 *
 * <p>Правду ці файли не містять — її дає бот без затримок і втрат, «еталон». Скільки «кадр»
 * відрізняється від еталона, рахує {@code experiments/analyze.py}.
 */
final class InterpolationProbe implements BotClient.Probe, AutoCloseable {

    /** Затримки інтерполяції в інтервалах снапшота; у грі — 2. */
    static final int[] DELAYS = {1, 2, 3, 4};
    private static final int BUFFER = 64;
    private static final int MAX_PLAYERS = 4;
    /** Кадр пишемо кожен третій тік бота: 10 разів на секунду вистачає, а файли втричі менші. */
    private static final int FRAME_EVERY = 3;
    /** Наскільки швидко оцінка серверного часу йде за новими снапшотами. */
    private static final double CLOCK_SMOOTHING = 0.05;

    private final long originNanos;
    private final double ticksPerNano;
    private final int snapshotInterval;
    private final BufferedWriter snapshots;
    private final BufferedWriter frames;

    private final int[] ticks = new int[BUFFER];
    private final float[][] xs = new float[BUFFER][MAX_PLAYERS];
    private final float[][] ys = new float[BUFFER][MAX_PLAYERS];
    private final boolean[][] present = new boolean[BUFFER][MAX_PLAYERS];
    private int count;
    private int newest = -1;
    /** Оцінка: серверний тік у момент t = offset + t · ticksPerNano. NaN — снапшотів ще не було. */
    private double offset = Double.NaN;
    private int frame;

    /**
     * @param originNanos спільний для всіх ботів нуль часу — щоб аналіз міг зіставити їхні записи
     * @param drawFrames  false — для еталонного бота, якому кадри не потрібні
     */
    InterpolationProbe(Path directory, String name, long originNanos, int tickRate, int snapshotInterval,
                       boolean drawFrames) throws IOException {
        this.originNanos = originNanos;
        this.ticksPerNano = tickRate / 1e9;
        this.snapshotInterval = snapshotInterval;
        this.snapshots = Files.newBufferedWriter(directory.resolve(name + "-snapshots.csv"), StandardCharsets.UTF_8);
        this.snapshots.write("t_ms,tick,player,x,y\n");
        if (drawFrames) {
            this.frames = Files.newBufferedWriter(directory.resolve(name + "-frames.csv"), StandardCharsets.UTF_8);
            this.frames.write("t_ms,delay,render_tick,player,x,y,underrun\n");
        } else {
            this.frames = null;
        }
    }

    @Override
    public synchronized void onSnapshot(long nanos, SnapshotMessage snapshot) {
        int slot = (newest + 1) % BUFFER;
        ticks[slot] = snapshot.serverTick();
        java.util.Arrays.fill(present[slot], false);
        double t = millis(nanos);
        for (SnapshotMessage.PlayerState p : snapshot.players()) {
            int i = p.clientIndex();
            if (i < 0 || i >= MAX_PLAYERS) {
                continue;
            }
            xs[slot][i] = p.posX();
            ys[slot][i] = p.posY();
            present[slot][i] = true;
            write(snapshots, String.format(Locale.ROOT, "%.1f,%d,%d,%.3f,%.3f%n", t, snapshot.serverTick(), i, p.posX(), p.posY()));
        }
        newest = slot;
        count = Math.min(count + 1, BUFFER);

        // Клієнт не знає справжнього серверного часу — лише коли який снапшот прийшов.
        // Тож годинник іде за приходами снапшотів, згладжено, щоб джитер не смикав картинку.
        double sample = snapshot.serverTick() - nanos * ticksPerNano;
        offset = Double.isNaN(offset) ? sample : offset + CLOCK_SMOOTHING * (sample - offset);
    }

    @Override
    public synchronized void onFrame(long nanos) {
        if (frames == null || Double.isNaN(offset) || frame++ % FRAME_EVERY != 0) {
            return;
        }
        double now = offset + nanos * ticksPerNano;
        double t = millis(nanos);
        for (int delay : DELAYS) {
            double render = now - delay * snapshotInterval;
            int before = -1;
            int after = -1;
            for (int k = 0; k < count; k++) {
                int slot = Math.floorMod(newest - k, BUFFER);
                if (ticks[slot] <= render) {
                    before = slot;
                    break;
                }
                after = slot;
            }
            if (before < 0) {
                continue; // такого старого стану в буфері вже немає
            }
            boolean underrun = after < 0; // наступного снапшота ще немає — стоїмо на останньому
            for (int i = 0; i < MAX_PLAYERS; i++) {
                if (!present[before][i]) {
                    continue;
                }
                float x = xs[before][i];
                float y = ys[before][i];
                if (!underrun && present[after][i]) {
                    float f = (float) ((render - ticks[before]) / (ticks[after] - ticks[before]));
                    x += (xs[after][i] - x) * f;
                    y += (ys[after][i] - y) * f;
                }
                write(frames, String.format(Locale.ROOT, "%.1f,%d,%.2f,%d,%.3f,%.3f,%d%n",
                        t, delay, render, i, x, y, underrun ? 1 : 0));
            }
        }
    }

    private double millis(long nanos) {
        return (nanos - originNanos) / 1e6;
    }

    private static void write(BufferedWriter out, String line) {
        try {
            out.write(line);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        snapshots.close();
        if (frames != null) {
            frames.close();
        }
    }
}
