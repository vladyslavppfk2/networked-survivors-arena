package ua.diploma.survivors.server.session;

import java.net.InetSocketAddress;
import java.util.UUID;
import ua.diploma.survivors.server.replication.ClientReplicator;
import ua.diploma.survivors.protocol.transport.ReceivedPacketTracker;
import ua.diploma.survivors.protocol.transport.ReliableChannel;
import ua.diploma.survivors.protocol.transport.SentPacketLog;

/**
 * Усе, що сервер знає про одного підключеного гравця на рівні мережі.
 *
 * <p>Належить потоку свого матчу: жодних volatile і блокувань тут немає і не повинно бути.
 * Ігровий стан гравця (позиція, здоров'я) живе окремо, у симуляції, — сесія може
 * перепідключитись з нової адреси, а персонаж при цьому лишиться на місці.
 */
public final class ClientSession {

    public final InetSocketAddress address;
    public final int clientIndex;
    public final int sessionKey;
    public final UUID userId;
    public final String displayName;

    public final ReceivedPacketTracker received = new ReceivedPacketTracker();
    public final SentPacketLog sentLog = new SentPacketLog();
    public final ReliableChannel reliable = new ReliableChannel();
    public final InputBuffer inputs = new InputBuffer();
    public final EventQueue events = new EventQueue();
    /** Збирає снапшоти саме для цього клієнта (baseline, зона інтересу, пріоритети). Задає матч. */
    public ClientReplicator replicator;

    /** Коли востаннє чули хоч щось валідне — для таймауту. */
    public long lastReceivedNanos;
    /** Останній снапшот, який клієнт підтвердив, що отримав (стане baseline для delta). */
    public int lastSnapshotTickAcked;
    public boolean ready;

    public ClientSession(InetSocketAddress address, int clientIndex, int sessionKey,
                         UUID userId, String displayName, long nowNanos) {
        this.address = address;
        this.clientIndex = clientIndex;
        this.sessionKey = sessionKey;
        this.userId = userId;
        this.displayName = displayName;
        this.lastReceivedNanos = nowNanos;
    }

    /** RTT для таймерів повтору; поки вимірів немає — консервативні 100 мс. */
    public double rttMillisOrDefault() {
        return sentLog.rtt().hasSample() ? sentLog.rtt().rttMillis() : 100.0;
    }
}
