package ua.diploma.survivors.protocol.token;

import java.util.List;
import java.util.UUID;
import ua.diploma.survivors.protocol.Loadout;

/**
 * «Квиток» на підключення до матчу (ADR-006, NETWORK_PROTOCOL.md §3.2).
 *
 * <p>Видає його backend, коли лобі стартує, і підписує своїм приватним ключем. Game server
 * знає лише публічний ключ і може перевірити квиток сам, нікого не питаючи. Завдяки цьому
 * ігровий сервер узагалі не залежить від REST і бази під час гри.
 *
 * <p>Клієнт токен не розбирає — для нього це просто непрозорі байти, які треба переслати.
 *
 * @param loadout герой, обраний у лобі, і його спорядження; підпис не дає підмінити їх по дорозі
 * @param roster усі учасники матчу; сервер не пустить нікого, кого тут немає
 * @param nonce  випадкові байти, щоб два токени з однаковими полями все одно відрізнялись
 */
public record ConnectToken(
        UUID matchId,
        UUID userId,
        String displayName,
        Loadout loadout,
        List<UUID> roster,
        long issuedAtMillis,
        long expiresAtMillis,
        byte[] nonce) {

    public static final int MAX_ROSTER = 4;
    public static final int NONCE_SIZE = 16;
    public static final int MAX_DISPLAY_NAME_BYTES = 32;

    public ConnectToken {
        roster = List.copyOf(roster);
        if (roster.isEmpty() || roster.size() > MAX_ROSTER) {
            throw new IllegalArgumentException("roster size must be 1.." + MAX_ROSTER);
        }
        if (nonce.length != NONCE_SIZE) {
            throw new IllegalArgumentException("nonce must be " + NONCE_SIZE + " bytes");
        }
    }

    /** Позиція гравця в roster — вона ж його слот (clientIndex) у матчі. */
    public int rosterIndex() {
        return roster.indexOf(userId);
    }
}
