package ua.diploma.survivors.protocol.message;

import java.nio.ByteBuffer;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.ProtocolException;

/**
 * Розрізання великого снапшота на пакети {@code SNAPSHOT_FRAGMENT} і збирання назад
 * (NETWORK_PROTOCOL.md §5.7).
 *
 * <p>Потрібне лише базовому режиму {@code full}: сотні ворогів у float32 не влазять у 1200 байт.
 * Фрагменти ненадійні: якщо загубився хоч один, весь снапшот пропадає, і клієнт чекає наступного.
 * Це навмисно — у дипломі саме так видно, чому повні снапшоти погано переносять втрати.
 *
 * <pre>
 * payload фрагмента: serverTick u32 | fragmentIndex u8 | fragmentCount u8 | шматок даних
 * </pre>
 */
public final class SnapshotFragments {

    public static final int HEADER_SIZE = 6;
    public static final int MAX_FRAGMENTS = 64;
    public static final int FRAGMENT_DATA_SIZE = ProtocolConstants.MAX_PAYLOAD_SIZE - HEADER_SIZE;
    /** Більшого снапшота протокол не передасть — сервер мусить укластися (або вмикати delta). */
    public static final int MAX_SNAPSHOT_SIZE = MAX_FRAGMENTS * FRAGMENT_DATA_SIZE;

    private SnapshotFragments() {
    }

    public static int fragmentCount(int snapshotLength) {
        return (snapshotLength + FRAGMENT_DATA_SIZE - 1) / FRAGMENT_DATA_SIZE;
    }

    /** Записує в {@code out} фрагмент номер {@code index} снапшота {@code data[0..length)}. */
    public static void writeFragment(ByteBuffer out, int serverTick, byte[] data, int length, int index) {
        int count = fragmentCount(length);
        if (count > MAX_FRAGMENTS || index < 0 || index >= count) {
            throw new IllegalArgumentException("bad fragment " + index + "/" + count);
        }
        int from = index * FRAGMENT_DATA_SIZE;
        int size = Math.min(FRAGMENT_DATA_SIZE, length - from);
        out.putInt(serverTick);
        out.put((byte) index);
        out.put((byte) count);
        out.put(data, from, size);
    }

    /**
     * Збирач на боці клієнта. Тримає лише один снапшот, що збирається: щойно прийшов фрагмент
     * новішого тіку, недозібраний старіший уже нікому не потрібен.
     */
    public static final class Assembler {

        private final byte[] buffer = new byte[MAX_SNAPSHOT_SIZE];
        private final boolean[] received = new boolean[MAX_FRAGMENTS];
        private int tick;
        private int count;
        private int receivedCount;
        private int length;
        private boolean active;

        /**
         * @return довжину зібраного снапшота в {@link #buffer()}, або −1, якщо ще не всі фрагменти
         */
        public int accept(ByteBuffer payload) {
            if (payload.remaining() < HEADER_SIZE + 1) {
                throw new ProtocolException("fragment too short");
            }
            int fragmentTick = payload.getInt();
            int index = payload.get() & 0xFF;
            int fragmentCount = payload.get() & 0xFF;
            int size = payload.remaining();
            if (fragmentCount == 0 || fragmentCount > MAX_FRAGMENTS || index >= fragmentCount
                    || size > FRAGMENT_DATA_SIZE
                    || (index < fragmentCount - 1 && size != FRAGMENT_DATA_SIZE)) {
                throw new ProtocolException("bad fragment header");
            }

            if (!active || Integer.compareUnsigned(fragmentTick, tick) > 0) {
                start(fragmentTick, fragmentCount);
            } else if (fragmentTick != tick) {
                return -1; // фрагмент старішого снапшота, який ми вже покинули
            } else if (fragmentCount != count) {
                throw new ProtocolException("fragment count changed within one snapshot");
            }
            if (received[index]) {
                return -1; // дублікат
            }
            payload.get(buffer, index * FRAGMENT_DATA_SIZE, size);
            received[index] = true;
            receivedCount++;
            if (index == count - 1) {
                length = index * FRAGMENT_DATA_SIZE + size;
            }
            if (receivedCount == count) {
                active = false;
                return length;
            }
            return -1;
        }

        public byte[] buffer() {
            return buffer;
        }

        private void start(int newTick, int newCount) {
            tick = newTick;
            count = newCount;
            receivedCount = 0;
            active = true;
            java.util.Arrays.fill(received, 0, MAX_FRAGMENTS, false);
        }
    }
}
