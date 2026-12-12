package ua.diploma.survivors.protocol.message;

import java.nio.ByteBuffer;

/**
 * PING/PONG — heartbeat і вимірювання часу (NETWORK_PROTOCOL.md §3.3).
 *
 * <p>Час відправника повертається назад як є, тож RTT рахує той, хто питав, своїм
 * власним годинником — годинники клієнта й сервера синхронізувати не потрібно.
 */
public final class PingMessages {

    private PingMessages() {
    }

    public record Ping(int pingId, long senderTimeMicros) {
        public void write(ByteBuffer buf) {
            buf.putShort((short) pingId);
            buf.putLong(senderTimeMicros);
        }

        public static Ping read(ByteBuffer buf) {
            return new Ping(Payloads.u16(buf), Payloads.i64(buf));
        }
    }

    /**
     * @param serverTick         поточний тік сервера — клієнт з нього підлаштовує свій годинник
     * @param processingMicros   скільки PING пролежав у сервері до відповіді; віднімається з RTT,
     *                           щоб не плутати мережеву затримку з тим, що ми чекали на тік
     */
    public record Pong(int pingId, long echoTimeMicros, int serverTick, int processingMicros) {
        public void write(ByteBuffer buf) {
            buf.putShort((short) pingId);
            buf.putLong(echoTimeMicros);
            buf.putInt(serverTick);
            buf.putInt(processingMicros);
        }

        public static Pong read(ByteBuffer buf) {
            return new Pong(Payloads.u16(buf), Payloads.i64(buf), Payloads.i32(buf), Payloads.i32(buf));
        }
    }
}
