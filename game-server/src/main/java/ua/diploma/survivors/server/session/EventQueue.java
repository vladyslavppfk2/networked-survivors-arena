package ua.diploma.survivors.server.session;

import java.util.List;
import ua.diploma.survivors.protocol.message.GameEvent;

/**
 * Події, які ще треба доставити одному клієнту (NETWORK_PROTOCOL.md §6).
 *
 * <p>Механіка проста і не потребує окремих підтверджень:
 * <ol>
 *   <li>кожна подія отримує номер {@code eventSeq} (u16, по колу);</li>
 *   <li>у кожен снапшот кладемо всі ще не підтверджені події по порядку — тож вистачає
 *       передати номер першої ({@code eventFrom}) і кількість;</li>
 *   <li>запам'ятовуємо тік снапшота, в якому подію відправили вперше;</li>
 *   <li>коли клієнт в INPUT повідомляє {@code lastSnapshotTick} ≥ цього тіку — він гарантовано
 *       отримав снапшот із цією подією, і її можна забути.</li>
 * </ol>
 * Пункт 4 працює, бо подію ми повторюємо в <i>кожному</i> снапшоті до підтвердження: який би
 * снапшот після першої відправки не дійшов, подія в ньому була.
 */
public final class EventQueue {

    /** Скільки подій тримаємо. Якщо клієнт довго не підтверджує, найстаріші викидаємо. */
    public static final int CAPACITY = 1024;

    private final GameEvent[] events = new GameEvent[CAPACITY];
    private final int[] firstSentTick = new int[CAPACITY];
    private int head;
    private int size;
    /** eventSeq події в голові черги. */
    private int headSeq;
    private long dropped;

    public void push(GameEvent event) {
        if (size == CAPACITY) {
            // Клієнт не підтверджує вже понад тисячу подій — він, найімовірніше, відвалюється.
            // Найстаріша подія втрачається; лічильник потрапить у метрики.
            popHead();
            dropped++;
        }
        int index = (head + size) % CAPACITY;
        events[index] = event;
        firstSentTick[index] = 0;
        size++;
    }

    /**
     * Додає в {@code out} події для снапшота тіку {@code snapshotTick} (не більше {@code max})
     * і повертає {@code eventFrom} — номер першої з них.
     */
    public int collect(int snapshotTick, List<GameEvent> out, int max) {
        int count = Math.min(size, max);
        for (int k = 0; k < count; k++) {
            int index = (head + k) % CAPACITY;
            out.add(events[index]);
            if (firstSentTick[index] == 0) {
                firstSentTick[index] = snapshotTick;
            }
        }
        return headSeq;
    }

    /** Клієнт отримав снапшот {@code lastSnapshotTick} — усе, що було в ньому, доставлено. */
    public void acknowledge(int lastSnapshotTick) {
        while (size > 0) {
            int sent = firstSentTick[head];
            if (sent == 0 || sent > lastSnapshotTick) {
                return;
            }
            popHead();
        }
    }

    public int size() {
        return size;
    }

    public long dropped() {
        return dropped;
    }

    private void popHead() {
        events[head] = null;
        head = (head + 1) % CAPACITY;
        size--;
        headSeq = (headSeq + 1) & 0xFFFF;
    }
}
