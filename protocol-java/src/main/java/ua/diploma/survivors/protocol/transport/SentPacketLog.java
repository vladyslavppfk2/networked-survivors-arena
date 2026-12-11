package ua.diploma.survivors.protocol.transport;

import java.util.function.IntConsumer;
import ua.diploma.survivors.protocol.packet.SequenceNumbers;

/**
 * Журнал наших відправлених пакетів: видає номери, ловить підтвердження з чужих заголовків,
 * рахує з них RTT і втрати.
 *
 * <p>Кільцевий буфер на 1024 записи. При 30 пакетах/с це ~34 секунди історії —
 * значно більше, ніж будь-яке підтвердження може «запізнитися».
 */
public final class SentPacketLog {

    private static final int SIZE = 1024;
    /** Пакет без підтвердження довше за секунду вважаємо втраченим. */
    private static final long LOSS_TIMEOUT_NANOS = 1_000_000_000L;

    private final int[] sequences = new int[SIZE];
    private final long[] sentAtNanos = new long[SIZE];
    private final boolean[] used = new boolean[SIZE];
    private final boolean[] acked = new boolean[SIZE];
    private final boolean[] countedLost = new boolean[SIZE];
    private final RttEstimator rtt = new RttEstimator();

    // Починаємо з 1, а не з 0: поки інша сторона ще нічого від нас не отримала,
    // вона шле ack = 0, і пакет №0 помилково виглядав би підтвердженим.
    private int nextSequence = 1;
    private long sent;
    private long ackedCount;
    private long lost;

    public int nextSequence() {
        int seq = nextSequence;
        nextSequence = SequenceNumbers.next(nextSequence);
        return seq;
    }

    public void onSent(int sequence, long nowNanos) {
        int slot = sequence % SIZE;
        sequences[slot] = sequence;
        sentAtNanos[slot] = nowNanos;
        used[slot] = true;
        acked[slot] = false;
        countedLost[slot] = false;
        sent++;
    }

    /**
     * Розбирає {@code ack}/{@code ackBits} із заголовка вхідного пакета.
     *
     * @param onAcked викликається один раз для кожного нашого пакета, який щойно став підтвердженим
     *                (через це надійний канал дізнається, що повідомлення дійшли)
     */
    public void processAcks(int ack, int ackBits, long nowNanos, IntConsumer onAcked) {
        markAcked(ack, nowNanos, onAcked);
        for (int i = 0; i < ReceivedPacketTracker.WINDOW; i++) {
            if ((ackBits & (1 << i)) != 0) {
                markAcked((ack - 1 - i) & SequenceNumbers.MASK, nowNanos, onAcked);
            }
        }
    }

    private void markAcked(int sequence, long nowNanos, IntConsumer onAcked) {
        int slot = sequence % SIZE;
        if (!used[slot] || acked[slot] || sequences[slot] != sequence) {
            return;
        }
        acked[slot] = true;
        ackedCount++;
        if (countedLost[slot]) {
            // Підтвердження прийшло пізніше за таймаут — пакет не загубився, просто запізнився.
            countedLost[slot] = false;
            lost--;
        }
        rtt.addSample((nowNanos - sentAtNanos[slot]) / 1_000_000.0);
        onAcked.accept(sequence);
    }

    /**
     * Позначає як втрачені пакети без підтвердження старші за секунду. Викликати раз на якийсь час
     * (наприклад, раз на секунду) — прохід по 1024 записах коштує мізерно мало.
     */
    public void sweepLost(long nowNanos) {
        for (int i = 0; i < SIZE; i++) {
            if (used[i] && !acked[i] && !countedLost[i] && nowNanos - sentAtNanos[i] > LOSS_TIMEOUT_NANOS) {
                countedLost[i] = true;
                lost++;
            }
        }
    }

    public RttEstimator rtt() {
        return rtt;
    }

    public long sent() {
        return sent;
    }

    public long acked() {
        return ackedCount;
    }

    public long lost() {
        return lost;
    }
}
