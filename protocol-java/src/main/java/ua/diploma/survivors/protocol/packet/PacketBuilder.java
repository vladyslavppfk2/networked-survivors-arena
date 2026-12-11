package ua.diploma.survivors.protocol.packet;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import ua.diploma.survivors.protocol.PacketType;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.bits.BitWriter;

/**
 * Збирає один пакет у власному буфері на 1200 байт.
 *
 * <p>Типовий порядок:
 * <pre>{@code
 * ByteBuffer payload = builder.begin(header);
 * message.write(payload);           // або bits() ... endBits(writer)
 * int length = builder.seal();      // дописує CRC
 * send(builder.array(), length);
 * }</pre>
 *
 * Буфер перевикористовується між пакетами, щоб не створювати по масиву на кожну відправку.
 * Тому один builder — на один потік, і після {@code send} його вміст уже можна перезаписувати
 * (транспорт або відправляє одразу, або сам робить копію).
 */
public final class PacketBuilder {

    private final byte[] data = new byte[ProtocolConstants.MAX_PACKET_SIZE];
    private final ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);

    /** Пише заголовок і повертає буфер, встановлений на початок payload. */
    public ByteBuffer begin(PacketHeader header) {
        buffer.clear();
        buffer.putShort((short) ProtocolConstants.PROTOCOL_ID);
        buffer.put((byte) ProtocolConstants.PROTOCOL_VERSION);
        buffer.put((byte) header.type().code());
        buffer.putInt(0); // місце під CRC, заповнимо в seal()
        buffer.putInt(header.sessionKey());
        buffer.putShort((short) header.sequence());
        buffer.putShort((short) header.ack());
        buffer.putInt(header.ackBits());
        return buffer;
    }

    public ByteBuffer begin(PacketType type) {
        return begin(PacketHeader.handshake(type));
    }

    /** Бітовий запис payload з поточної позиції. Після запису обов'язково {@link #endBits}. */
    public BitWriter bits() {
        return new BitWriter(data, buffer.position(), data.length - buffer.position());
    }

    public void endBits(BitWriter writer) {
        buffer.position(buffer.position() + writer.flush());
    }

    /** Закриває пакет: рахує CRC і повертає повну довжину в байтах. */
    public int seal() {
        int length = buffer.position();
        buffer.putInt(PacketCrc.CRC_OFFSET, PacketCrc.compute(data, 0, length));
        return length;
    }

    public byte[] array() {
        return data;
    }
}
