package ua.diploma.survivors.backend.match;

import java.io.IOException;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ua.diploma.survivors.backend.common.BackendProperties;
import ua.diploma.survivors.protocol.Loadout;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.token.ConnectToken;
import ua.diploma.survivors.protocol.token.ConnectTokens;
import ua.diploma.survivors.protocol.token.Ed25519Keys;

/**
 * Видає гравцям квитки на матч. Це єдине місце, де використовується приватний ключ: game server
 * має лише публічний, тож перевірити квиток може, а виписати — ні.
 */
@Service
public class ConnectTokenIssuer {

    private final PrivateKey key;
    private final BackendProperties.GameServer server;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    ConnectTokenIssuer(BackendProperties properties, Clock clock) {
        this.server = properties.gameServer();
        this.clock = clock;
        Path keyFile = Path.of(server.connectTokenPrivateKeyFile());
        try {
            this.key = Ed25519Keys.readPrivate(keyFile);
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalStateException("Cannot read connect token private key " + keyFile.toAbsolutePath()
                    + ". Generate keys with: gradlew genKeys", e);
        }
    }

    /** Усе, що потрібно клієнту, щоб підключитися по UDP. */
    public record MatchTicket(UUID matchId, String serverHost, int serverPort, String connectToken,
                              Instant expiresAt, int protocolVersion) {
    }

    public MatchTicket issue(UUID matchId, UUID userId, String displayName, Loadout loadout, List<UUID> roster) {
        byte[] nonce = new byte[ConnectToken.NONCE_SIZE];
        random.nextBytes(nonce);
        Instant now = clock.instant();
        Instant expires = now.plus(server.connectTokenTtl());
        byte[] token = ConnectTokens.sign(new ConnectToken(matchId, userId, displayName, loadout, roster,
                now.toEpochMilli(), expires.toEpochMilli(), nonce), key);
        return new MatchTicket(matchId, server.publicHost(), server.publicPort(),
                Base64.getEncoder().encodeToString(token), expires, ProtocolConstants.PROTOCOL_VERSION);
    }
}
