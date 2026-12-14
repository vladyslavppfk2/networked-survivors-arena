package ua.diploma.survivors.bots;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Loadout;
import ua.diploma.survivors.protocol.token.ConnectToken;
import ua.diploma.survivors.protocol.token.ConnectTokens;
import ua.diploma.survivors.protocol.token.Ed25519Keys;

/**
 * Локальна «заміна backend» для розробки: генерує ключі і видає підписані connect token-и.
 *
 * <p>У справжній системі токени видаватиме backend при старті лобі (Phase 7). Поки його немає,
 * боти й Unity-клієнт підписують токени dev-ключем, публічна половина якого лежить у сервера.
 * Ключі зберігаються в {@code dev-keys/} і в git не потрапляють.
 */
public final class DevTokens {

    public static final Path DEFAULT_DIR = Path.of("dev-keys");
    public static final String PRIVATE_FILE = "connect-token-private.key";
    public static final String PUBLIC_FILE = "connect-token-public.key";
    private static final long TOKEN_LIFETIME_MILLIS = 30_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private DevTokens() {
    }

    /** Створює пару ключів. Існуючі не перезаписує без {@code force} — інакше зламаються вже видані токени. */
    public static void generateKeys(Path dir, boolean force) throws IOException {
        Path privateFile = dir.resolve(PRIVATE_FILE);
        Path publicFile = dir.resolve(PUBLIC_FILE);
        if (!force && (Files.exists(privateFile) || Files.exists(publicFile))) {
            throw new IOException("Keys already exist in " + dir.toAbsolutePath() + " (use --force to replace them)");
        }
        Files.createDirectories(dir);
        KeyPair pair = Ed25519Keys.generate();
        Files.writeString(privateFile, Ed25519Keys.encode(pair.getPrivate()) + "\n", StandardCharsets.UTF_8);
        Files.writeString(publicFile, Ed25519Keys.encode(pair.getPublic()) + "\n", StandardCharsets.UTF_8);
    }

    /** Токени для всіх учасників одного нового матчу; усі — базовим героєм. */
    public static List<byte[]> issueForNewMatch(PrivateKey key, int players, String namePrefix) {
        return issueForNewMatch(key, players, namePrefix, List.of(Hero.DEFAULT));
    }

    /** @param heroes герої по черзі; якщо гравців більше, список повторюється */
    public static List<byte[]> issueForNewMatch(PrivateKey key, int players, String namePrefix, List<Hero> heroes) {
        UUID matchId = UUID.randomUUID();
        List<UUID> roster = new ArrayList<>(players);
        for (int i = 0; i < players; i++) {
            roster.add(UUID.randomUUID());
        }
        long now = System.currentTimeMillis();
        List<byte[]> tokens = new ArrayList<>(players);
        for (int i = 0; i < players; i++) {
            byte[] nonce = new byte[ConnectToken.NONCE_SIZE];
            RANDOM.nextBytes(nonce);
            ConnectToken token = new ConnectToken(matchId, roster.get(i), namePrefix + "-" + (i + 1),
                    Loadout.basic(heroes.get(i % heroes.size())), roster,
                    now, now + TOKEN_LIFETIME_MILLIS, nonce);
            tokens.add(ConnectTokens.sign(token, key));
        }
        return tokens;
    }
}
