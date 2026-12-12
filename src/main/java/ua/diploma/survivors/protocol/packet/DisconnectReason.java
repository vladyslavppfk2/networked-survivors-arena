package ua.diploma.survivors.protocol.packet;

/**
 * Причина відмови в підключенні або розриву (NETWORK_PROTOCOL.md §3.2).
 * Код ходить по мережі одним байтом, тому порядок констант значення не має — важить лише {@link #code}.
 */
public enum DisconnectReason {
    UNKNOWN(0),
    INVALID_TOKEN(1),
    TOKEN_EXPIRED(2),
    MATCH_FULL(3),
    NOT_IN_ROSTER(4),
    VERSION_MISMATCH(5),
    TIMEOUT(6),
    KICKED(7),
    SERVER_SHUTDOWN(8),
    MATCH_ENDED(9),
    CLIENT_QUIT(10),
    SERVER_FULL(11);

    private final int code;

    DisconnectReason(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    /** Невідомий код не є помилкою протоколу — просто показуємо «невідома причина». */
    public static DisconnectReason fromCode(int code) {
        for (DisconnectReason reason : values()) {
            if (reason.code == code) {
                return reason;
            }
        }
        return UNKNOWN;
    }
}
