package ua.diploma.survivors.protocol.packet;

/**
 * Порівняння 16-бітних номерів пакетів з урахуванням переповнення.
 *
 * <p>На 30 пакетах за секунду лічильник u16 обертається приблизно раз на 36 хвилин,
 * тож звичайне {@code a > b} колись збреше: після 65535 іде 0, і новий пакет
 * виглядатиме «старшим». Тому вважаємо, що {@code a} новіше за {@code b}, якщо
 * воно попереду не більше ніж на пів кола (32768). Прийом класичний, див. Gaffer On Games,
 * «Reliability and Congestion Avoidance over UDP».
 */
public final class SequenceNumbers {

    public static final int MASK = 0xFFFF;
    private static final int HALF = 0x8000;

    private SequenceNumbers() {
    }

    public static boolean isNewer(int a, int b) {
        int diff = (a - b) & MASK;
        return diff != 0 && diff < HALF;
    }

    /** На скільки {@code newer} попереду {@code older} (0..65535), з урахуванням переповнення. */
    public static int distance(int newer, int older) {
        return (newer - older) & MASK;
    }

    public static int next(int sequence) {
        return (sequence + 1) & MASK;
    }
}
