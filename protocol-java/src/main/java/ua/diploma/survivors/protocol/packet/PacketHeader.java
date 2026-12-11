package ua.diploma.survivors.protocol.packet;

import ua.diploma.survivors.protocol.PacketType;

/**
 * Розібраний заголовок пакета (20 байт, NETWORK_PROTOCOL.md §2). CRC тут немає —
 * її перевіряє {@link PacketReader} ще до того, як заголовок стане об'єктом.
 *
 * @param sessionKey ключ сесії; 0 до завершення handshake
 * @param sequence   номер цього пакета (u16)
 * @param ack        найновіший пакет, який відправник отримав від нас (u16)
 * @param ackBits    біт i = «отримав пакет ack − 1 − i»
 */
public record PacketHeader(PacketType type, int sessionKey, int sequence, int ack, int ackBits) {

    /** Заголовок для пакетів handshake: сесії ще немає, тому все, крім типу, нульове. */
    public static PacketHeader handshake(PacketType type) {
        return new PacketHeader(type, 0, 0, 0, 0);
    }
}
