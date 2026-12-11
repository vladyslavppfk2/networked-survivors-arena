package ua.diploma.survivors.server.match;

import java.net.InetSocketAddress;
import ua.diploma.survivors.protocol.packet.PacketHeader;
import ua.diploma.survivors.protocol.token.ConnectToken;

/**
 * Те, що інші потоки можуть «покласти» матчу в чергу. Матч розбирає чергу на початку кожного тіку.
 *
 * <p>Події незмінні (record-и), тому їх безпечно передавати між потоками без блокувань.
 */
public sealed interface MatchEvent {

    /** Гравець пройшов handshake і хоче в цей матч. */
    record JoinRequest(InetSocketAddress from, ConnectToken token) implements MatchEvent {
    }

    /** Звичайний пакет від підключеного гравця. {@code data} — власна копія, не буфер транспорту. */
    record IncomingPacket(InetSocketAddress from, PacketHeader header, byte[] data, long receivedAtNanos)
            implements MatchEvent {
    }
}
