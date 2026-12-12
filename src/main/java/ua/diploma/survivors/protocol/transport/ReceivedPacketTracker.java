package ua.diploma.survivors.protocol.transport;

import ua.diploma.survivors.protocol.packet.SequenceNumbers;

/**
 * Запам'ятовує, які пакети ми отримали, щоб повідомити про це іншу сторону
 * полями {@code ack} і {@code ackBits} у заголовку кожного нашого пакета.
 *
 * <p>Ідея: окремих ACK-пакетів немає. Ми й так шлемо дані 15–30 разів на секунду,
 * тож підтвердження «їдуть безкоштовно» в заголовку. 32 біти покривають останні 33 пакети,
 * а при надсиланні 30 пакетів/с це понад секунду історії — вистачає з запасом,
 * навіть якщо кілька наших пакетів із підтвердженнями теж загубляться.
 *
 * <p>Заодно трекер відсіює дублікати: UDP може доставити той самий пакет двічі.
 */
public final class ReceivedPacketTracker {

    /** Скільки пакетів позаду найновішого ми ще пам'ятаємо. Старші вважаємо застарілими. */
    public static final int WINDOW = 32;

    private int latest;
    private int ackBits;
    private boolean anyReceived;

    /**
     * Реєструє отриманий пакет.
     *
     * @return {@code false}, якщо це дублікат або пакет надто старий — такий слід відкинути
     */
    public boolean onReceived(int sequence) {
        if (!anyReceived) {
            anyReceived = true;
            latest = sequence;
            ackBits = 0;
            return true;
        }
        if (SequenceNumbers.isNewer(sequence, latest)) {
            int diff = SequenceNumbers.distance(sequence, latest);
            // Зсуваємо вікно вперед. Обережно: у Java (x << 32) == x, а не 0,
            // тому великі стрибки обробляємо окремо.
            int shifted = diff >= 32 ? 0 : ackBits << diff;
            if (diff <= WINDOW) {
                shifted |= 1 << (diff - 1); // попередній «найновіший» тепер теж у бітах
            }
            ackBits = shifted;
            latest = sequence;
            return true;
        }
        int behind = SequenceNumbers.distance(latest, sequence);
        if (behind == 0 || behind > WINDOW) {
            return false;
        }
        int bit = 1 << (behind - 1);
        if ((ackBits & bit) != 0) {
            return false;
        }
        ackBits |= bit;
        return true;
    }

    /** Значення для поля {@code ack} нашого наступного пакета. */
    public int ack() {
        return anyReceived ? latest : 0;
    }

    public int ackBits() {
        return ackBits;
    }
}
