package ua.diploma.survivors.protocol.transport;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import ua.diploma.survivors.protocol.message.ReliableMessage;
import ua.diploma.survivors.protocol.packet.SequenceNumbers;

/**
 * Надійна впорядкована доставка поверх UDP — для рідкісних, але важливих подій
 * («гравець приєднався», «матч закінчився», «я обрав апгрейд»).
 *
 * <p>Відправка: кожне повідомлення лежить у черзі, доки пакет, який його ніс, не підтвердять.
 * Якщо підтвердження довго немає — шлемо повідомлення ще раз (у новому пакеті).
 * Окремих ACK для повідомлень немає: досить того, що {@link SentPacketLog} повідомив
 * «пакет №N дійшов», а ми пам'ятаємо, які повідомлення були в пакеті №N.
 *
 * <p>Приймання: повідомлення можуть прийти двічі (повтор) або не по порядку (перший пакет
 * загубився, другий дійшов). Тримаємо їх у буфері і віддаємо далі строго за номером.
 *
 * <p>Чому не TCP для цього? Тоді б у нас було два з'єднання, і втрата в TCP могла б
 * затримати подію «гравець помер» відносно снапшотів. Так усе їде одним каналом
 * і підпорядковується одній логіці.
 */
public final class ReliableChannel {

    /** Більше непідтверджених повідомлень — ознака, що з'єднання фактично мертве. */
    public static final int WINDOW = 256;
    private static final int PACKET_LOG_SIZE = 1024;
    private static final long MIN_RESEND_NANOS = 100_000_000L;

    // ---- відправка ----
    private int nextSendId;
    private final LinkedHashMap<Integer, Pending> pending = new LinkedHashMap<>();
    private final int[] packetSequences = new int[PACKET_LOG_SIZE];
    private final int[][] packetMessageIds = new int[PACKET_LOG_SIZE][];

    // ---- приймання ----
    private int nextReceiveId;
    private final Map<Integer, ReliableMessage> outOfOrder = new HashMap<>();
    private long duplicatesReceived;

    private static final class Pending {
        final ReliableMessage message;
        long lastSentNanos = Long.MIN_VALUE;

        Pending(ReliableMessage message) {
            this.message = message;
        }
    }

    /** Ставить повідомлення в чергу. Виняток означає, що інша сторона давно нічого не підтверджує. */
    public void enqueue(int type, byte[] data) {
        if (pending.size() >= WINDOW) {
            throw new IllegalStateException("reliable send window is full");
        }
        int id = nextSendId;
        nextSendId = SequenceNumbers.next(nextSendId);
        pending.put(id, new Pending(new ReliableMessage(id, type, data)));
    }

    /**
     * Повідомлення, які час (пере)надіслати, — найстаріші першими, поки вміщаються в {@code maxBytes}.
     *
     * @param rttMillis поточна оцінка RTT; чекати на підтвердження довше за ~1.25 RTT немає сенсу
     */
    public List<ReliableMessage> collectDue(long nowNanos, double rttMillis, int maxBytes) {
        long resendNanos = Math.max(MIN_RESEND_NANOS, (long) (rttMillis * 1.25 * 1_000_000));
        List<ReliableMessage> due = new ArrayList<>();
        int bytes = 1; // байт з кількістю повідомлень
        for (Pending p : pending.values()) {
            if (due.size() == ReliableMessage.MAX_PER_PACKET) {
                break;
            }
            if (p.lastSentNanos != Long.MIN_VALUE && nowNanos - p.lastSentNanos < resendNanos) {
                continue;
            }
            int size = p.message.encodedSize();
            if (bytes + size > maxBytes) {
                break;
            }
            bytes += size;
            p.lastSentNanos = nowNanos;
            due.add(p.message);
        }
        return due;
    }

    /** Запам'ятовує, що пакет {@code sequence} повіз ці повідомлення. */
    public void onPacketSent(int sequence, List<ReliableMessage> messages) {
        int slot = sequence % PACKET_LOG_SIZE;
        int[] ids = new int[messages.size()];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = messages.get(i).id();
        }
        packetSequences[slot] = sequence;
        packetMessageIds[slot] = ids;
    }

    /** Колбек для {@link SentPacketLog#processAcks}: пакет дійшов — його повідомлення більше не чекають. */
    public void onPacketAcked(int sequence) {
        int slot = sequence % PACKET_LOG_SIZE;
        int[] ids = packetMessageIds[slot];
        if (ids == null || packetSequences[slot] != sequence) {
            return;
        }
        for (int id : ids) {
            pending.remove(id);
        }
        packetMessageIds[slot] = null;
    }

    public int pendingCount() {
        return pending.size();
    }

    /**
     * Приймає повідомлення з вхідного пакета і віддає в {@code deliver} усі, що вже можна
     * видати по порядку. Дублікати й «надто далекі» номери мовчки відкидаються.
     */
    public void receive(List<ReliableMessage> messages, Consumer<ReliableMessage> deliver) {
        for (ReliableMessage m : messages) {
            int ahead = SequenceNumbers.distance(m.id(), nextReceiveId);
            // Нормальні номери — від очікуваного і до +WINDOW. Усе інше або позаду
            // (повтор того, що ми вже видали), або нереально далеко попереду (сміття).
            if (ahead >= WINDOW) {
                duplicatesReceived++;
                continue;
            }
            if (outOfOrder.putIfAbsent(m.id(), m) != null) {
                duplicatesReceived++;
            }
        }
        ReliableMessage next;
        while ((next = outOfOrder.remove(nextReceiveId)) != null) {
            nextReceiveId = SequenceNumbers.next(nextReceiveId);
            deliver.accept(next);
        }
    }

    public long duplicatesReceived() {
        return duplicatesReceived;
    }

    /** Для тестів і діагностики: id найстарішого непідтвердженого повідомлення або -1. */
    int oldestPendingId() {
        Iterator<Integer> it = pending.keySet().iterator();
        return it.hasNext() ? it.next() : -1;
    }
}
