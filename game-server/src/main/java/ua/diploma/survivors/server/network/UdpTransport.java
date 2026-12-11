package ua.diploma.survivors.server.network;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.DatagramChannel;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.diploma.survivors.protocol.ProtocolConstants;

/**
 * UDP-транспорт на {@link DatagramChannel} (ADR-003).
 *
 * <p>Один потік {@code net-io} у блокуючому режимі читає датаграми і робить найдешевшу
 * перевірку (розмір, magic, версія). Усе складніше — CRC, сесії, розбір повідомлень —
 * робить {@link PacketHandler} далі по ланцюжку.
 *
 * <p>Відправляти ({@link #send}) можна з будь-якого потоку: {@code DatagramChannel.send}
 * потокобезпечний, а UDP не має «з'єднання», яке можна було б зламати паралельним записом.
 */
public final class UdpTransport implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(UdpTransport.class);

    private final DatagramChannel channel;
    private final PacketHandler handler;
    private final Thread ioThread;
    private final LongAdder packetsReceived = new LongAdder();
    private final LongAdder packetsRejected = new LongAdder();
    private final LongAdder bytesReceived = new LongAdder();
    private final LongAdder bytesSent = new LongAdder();
    private volatile boolean running = true;

    public UdpTransport(InetSocketAddress bindAddress, PacketHandler handler) throws IOException {
        this.handler = handler;
        this.channel = DatagramChannel.open();
        channel.configureBlocking(true);
        channel.bind(bindAddress);
        this.ioThread = Thread.ofPlatform().name("net-io").daemon(false).unstarted(this::receiveLoop);
    }

    public void start() {
        ioThread.start();
    }

    public InetSocketAddress localAddress() {
        try {
            return (InetSocketAddress) channel.getLocalAddress();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public void send(byte[] data, int length, SocketAddress to) {
        try {
            bytesSent.add(channel.send(ByteBuffer.wrap(data, 0, length), to));
        } catch (ClosedChannelException e) {
            // Сервер зупиняється — пакети, які ще намагаються відправити матчі, просто губляться.
        } catch (IOException e) {
            // UDP-відправка майже ніколи не падає; якщо все ж — один втрачений пакет не привід
            // зупиняти гру, протокол переживе це як звичайну втрату.
            log.debug("UDP send to {} failed: {}", to, e.toString());
        }
    }

    private void receiveLoop() {
        // +1 байт: якщо датаграма заповнила буфер повністю, вона більша за дозволений ліміт.
        byte[] data = new byte[ProtocolConstants.MAX_PACKET_SIZE + 1];
        ByteBuffer buffer = ByteBuffer.wrap(data);
        while (running) {
            buffer.clear();
            SocketAddress from;
            try {
                from = channel.receive(buffer);
            } catch (ClosedChannelException e) {
                break;
            } catch (IOException e) {
                // На Windows сюди прилітає "ICMP port unreachable" від клієнта, що вже закрився.
                // Це не помилка сервера — читаємо далі.
                if (running) {
                    log.debug("UDP receive failed: {}", e.toString());
                }
                continue;
            }
            int length = buffer.position();
            packetsReceived.increment();
            bytesReceived.add(length);
            if (!passesQuickCheck(data, length)) {
                packetsRejected.increment();
                continue;
            }
            try {
                handler.onPacket((InetSocketAddress) from, data, length);
            } catch (RuntimeException e) {
                // Помилка в обробнику одного пакета не повинна вбити потік, який читає всі пакети.
                packetsRejected.increment();
                log.warn("Packet handler failed for {}", from, e);
            }
        }
        log.debug("net-io stopped");
    }

    /** Перевірки з NETWORK_PROTOCOL.md §8, п.1–2, без CRC — на неї подивиться маршрутизатор. */
    static boolean passesQuickCheck(byte[] data, int length) {
        if (length < ProtocolConstants.HEADER_SIZE || length > ProtocolConstants.MAX_PACKET_SIZE) {
            return false;
        }
        int protocolId = (data[0] & 0xFF) | (data[1] & 0xFF) << 8;
        return protocolId == ProtocolConstants.PROTOCOL_ID && (data[2] & 0xFF) == ProtocolConstants.PROTOCOL_VERSION;
    }

    public void countRejected() {
        packetsRejected.increment();
    }

    public long packetsReceived() {
        return packetsReceived.sum();
    }

    public long packetsRejected() {
        return packetsRejected.sum();
    }

    public long bytesReceived() {
        return bytesReceived.sum();
    }

    public long bytesSent() {
        return bytesSent.sum();
    }

    @Override
    public void close() throws IOException {
        running = false;
        channel.close();
        try {
            ioThread.join(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
