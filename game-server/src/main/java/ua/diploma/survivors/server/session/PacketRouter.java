package ua.diploma.survivors.server.session;

import java.net.InetSocketAddress;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.diploma.survivors.protocol.PacketType;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.message.HandshakeMessages.Challenge;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ChallengeResponse;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ConnectRequest;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ReasonMessage;
import ua.diploma.survivors.protocol.packet.DisconnectReason;
import ua.diploma.survivors.protocol.packet.PacketBuilder;
import ua.diploma.survivors.protocol.packet.PacketHeader;
import ua.diploma.survivors.protocol.packet.PacketReader;
import ua.diploma.survivors.protocol.token.ConnectToken;
import ua.diploma.survivors.protocol.token.ConnectTokens;
import ua.diploma.survivors.protocol.token.TokenException;
import ua.diploma.survivors.server.match.Match;
import ua.diploma.survivors.server.match.MatchEvent;
import ua.diploma.survivors.server.match.MatchRegistry;
import ua.diploma.survivors.server.network.PacketHandler;
import ua.diploma.survivors.server.network.PacketSender;

/**
 * «Диспетчер на вході»: отримує кожен пакет у потоці net-io і вирішує, що з ним робити.
 *
 * <ul>
 *   <li>CONNECT_REQUEST — відповідаємо cookie, нічого не запам'ятовуючи;</li>
 *   <li>CHALLENGE_RESPONSE — перевіряємо cookie і токен, знаходимо або створюємо матч,
 *       передаємо гравця туди;</li>
 *   <li>усе інше — пересилаємо в чергу матчу, до якого належить адреса відправника.</li>
 * </ul>
 *
 * <p>Тут немає жодної ігрової логіки, і робота має бути дуже дешевою: поки router
 * думає над одним пакетом, решта чекає в буфері сокета.
 */
public final class PacketRouter implements PacketHandler {

    private static final Logger log = LoggerFactory.getLogger(PacketRouter.class);

    private final PublicKey tokenKey;
    private final MatchRegistry registry;
    private final ConnectionTable connections;
    private final PacketSender sender;
    private final HandshakeCookies cookies;
    private final RateLimiter rateLimiter;
    private final PacketBuilder packet = new PacketBuilder();
    private final LongAdder rejected = new LongAdder();

    public PacketRouter(PublicKey tokenKey, MatchRegistry registry, ConnectionTable connections,
                        PacketSender sender, int maxPacketsPerSecondPerAddress) {
        this.tokenKey = tokenKey;
        this.registry = registry;
        this.connections = connections;
        this.sender = sender;
        this.cookies = new HandshakeCookies(new SecureRandom());
        this.rateLimiter = new RateLimiter(maxPacketsPerSecondPerAddress);
    }

    @Override
    public void onPacket(InetSocketAddress from, byte[] data, int length) {
        long nowNanos = System.nanoTime();
        if (!rateLimiter.tryAcquire(from, nowNanos)) {
            rejected.increment();
            return;
        }
        PacketHeader header;
        try {
            header = PacketReader.readHeader(data, length);
        } catch (ProtocolException e) {
            rejected.increment();
            return;
        }
        try {
            switch (header.type()) {
                case CONNECT_REQUEST -> onConnectRequest(from, data, length);
                case CHALLENGE_RESPONSE -> onChallengeResponse(from, data, length);
                case INPUT, PING, PONG, RELIABLE, DISCONNECT -> forwardToMatch(from, header, data, length, nowNanos);
                // CHALLENGE, CONNECT_ACCEPT, SNAPSHOT тощо шле лише сервер. Від клієнта — це сміття.
                default -> rejected.increment();
            }
        } catch (ProtocolException e) {
            rejected.increment();
        }
    }

    private void onConnectRequest(InetSocketAddress from, byte[] data, int length) {
        // Розмір перевіряємо першим: короткий запит — спроба отримати відповідь, більшу за запит.
        if (length < ProtocolConstants.CONNECT_REQUEST_PADDED_SIZE) {
            rejected.increment();
            return;
        }
        // Токен тут лише розбираємо на формат, але НЕ перевіряємо підпис: це коштує CPU,
        // а адресу відправника ми ще не підтвердили. Підпис перевіримо після cookie.
        ConnectRequest.read(PacketReader.payload(data, length));
        Challenge challenge = new Challenge(cookies.issue(from, System.currentTimeMillis()));
        challenge.write(packet.begin(PacketType.CHALLENGE));
        sender.send(packet.array(), packet.seal(), from);
    }

    private void onChallengeResponse(InetSocketAddress from, byte[] data, int length) {
        ChallengeResponse response = ChallengeResponse.read(PacketReader.payload(data, length));
        long nowMillis = System.currentTimeMillis();
        if (!cookies.verify(response.cookie(), from, nowMillis)) {
            rejected.increment();
            return;
        }

        ConnectToken token;
        try {
            token = ConnectTokens.verify(response.token(), tokenKey, nowMillis);
        } catch (TokenException e) {
            log.info("Connection from {} denied: {}", from, e.getMessage());
            deny(from, e.reason());
            return;
        }

        Match match = registry.findOrCreate(token);
        if (match == null) {
            deny(from, DisconnectReason.SERVER_FULL);
            return;
        }
        Match current = connections.get(from);
        if (current != null && current != match) {
            // Та сама адреса вже грає в іншому матчі — так не буває у звичайного клієнта.
            deny(from, DisconnectReason.INVALID_TOKEN);
            return;
        }
        // Повторний CHALLENGE_RESPONSE (клієнт не отримав CONNECT_ACCEPT) теж іде в матч —
        // той побачить, що сесія вже є, і просто надішле підтвердження ще раз.
        connections.put(from, match);
        if (!match.post(new MatchEvent.JoinRequest(from, token))) {
            connections.remove(from, match);
            deny(from, DisconnectReason.MATCH_ENDED);
        }
    }

    private void forwardToMatch(InetSocketAddress from, PacketHeader header, byte[] data, int length, long nowNanos) {
        Match match = connections.get(from);
        if (match == null) {
            // Пакет від незнайомця. Не відповідаємо — інакше нас можна використати для відбиття трафіку.
            rejected.increment();
            return;
        }
        // Копія обов'язкова: data — буфер транспорту, його перезапише наступний пакет,
        // а матч обробить цей лише на своєму тіку.
        match.post(new MatchEvent.IncomingPacket(from, header, Arrays.copyOf(data, length), nowNanos));
    }

    private void deny(InetSocketAddress to, DisconnectReason reason) {
        new ReasonMessage(reason).write(packet.begin(PacketType.CONNECT_DENY));
        sender.send(packet.array(), packet.seal(), to);
    }

    public long rejectedPackets() {
        return rejected.sum();
    }
}
