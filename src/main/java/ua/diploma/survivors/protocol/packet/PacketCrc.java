package ua.diploma.survivors.protocol.packet;

import java.util.zip.CRC32;
import ua.diploma.survivors.protocol.ProtocolConstants;

/**
 * CRC32 пакета.
 *
 * <p>Рахуємо по всьому пакету, але поле самої CRC (байти 4..7) підставляємо нулями —
 * інакше контрольна сума залежала б сама від себе.
 *
 * <p>Перед даними «підсолюємо» CRC ідентифікатором протоколу і версією. Самих цих байтів
 * у пакеті й так вистачає, але сіль дає приємний бонус: якщо клієнт старої версії
 * десь змінить формат, а версію забуде підняти, його пакети все одно не зійдуться по CRC.
 */
public final class PacketCrc {

    static final int CRC_OFFSET = 4;
    private static final byte[] SALT = {
            (byte) ProtocolConstants.PROTOCOL_ID,
            (byte) (ProtocolConstants.PROTOCOL_ID >>> 8),
            (byte) ProtocolConstants.PROTOCOL_VERSION,
    };
    private static final byte[] ZEROS = new byte[4];

    private PacketCrc() {
    }

    public static int compute(byte[] packet, int offset, int length) {
        CRC32 crc = new CRC32();
        crc.update(SALT);
        crc.update(packet, offset, CRC_OFFSET);
        crc.update(ZEROS);
        int afterCrc = CRC_OFFSET + 4;
        crc.update(packet, offset + afterCrc, length - afterCrc);
        return (int) crc.getValue();
    }
}
