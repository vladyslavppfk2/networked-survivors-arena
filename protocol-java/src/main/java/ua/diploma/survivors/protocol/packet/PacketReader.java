package ua.diploma.survivors.protocol.packet;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import ua.diploma.survivors.protocol.PacketType;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.bits.BitReader;

/**
 * Перевіряє і розбирає вхідний пакет. Усі перевірки «формату» зібрані тут,
 * щоб код вище по стеку міг довіряти заголовку і думати лише про сенс повідомлення.
 */
public final class PacketReader {

    private PacketReader() {
    }

    /**
     * Перевіряє розмір, magic, версію, CRC і тип. Якщо щось не так — {@link ProtocolException}.
     */
    public static PacketHeader readHeader(byte[] data, int length) {
        if (length < ProtocolConstants.HEADER_SIZE || length > ProtocolConstants.MAX_PACKET_SIZE) {
            throw new ProtocolException("bad packet size " + length);
        }
        ByteBuffer buf = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN);
        if (Short.toUnsignedInt(buf.getShort(0)) != ProtocolConstants.PROTOCOL_ID) {
            throw new ProtocolException("bad protocol id");
        }
        if (Byte.toUnsignedInt(buf.get(2)) != ProtocolConstants.PROTOCOL_VERSION) {
            throw new ProtocolException("unsupported protocol version");
        }
        if (buf.getInt(PacketCrc.CRC_OFFSET) != PacketCrc.compute(data, 0, length)) {
            throw new ProtocolException("CRC mismatch");
        }
        PacketType type = PacketType.fromCode(Byte.toUnsignedInt(buf.get(3)));
        if (type == null) {
            throw new ProtocolException("unknown packet type");
        }
        return new PacketHeader(
                type,
                buf.getInt(8),
                Short.toUnsignedInt(buf.getShort(12)),
                Short.toUnsignedInt(buf.getShort(14)),
                buf.getInt(16));
    }

    /** Payload як little-endian буфер (для байт-вирівняних повідомлень). */
    public static ByteBuffer payload(byte[] data, int length) {
        return ByteBuffer.wrap(data, ProtocolConstants.HEADER_SIZE, length - ProtocolConstants.HEADER_SIZE)
                .slice()
                .order(ByteOrder.LITTLE_ENDIAN);
    }

    /** Payload для бітово упакованих повідомлень (INPUT, SNAPSHOT). */
    public static BitReader payloadBits(byte[] data, int length) {
        return new BitReader(data, ProtocolConstants.HEADER_SIZE, length - ProtocolConstants.HEADER_SIZE);
    }
}
