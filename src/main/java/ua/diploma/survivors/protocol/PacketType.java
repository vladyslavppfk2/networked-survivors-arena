package ua.diploma.survivors.protocol;

/**
 * Типи пакетів, див. docs/NETWORK_PROTOCOL.md §3.
 */
public enum PacketType {
    CONNECT_REQUEST(0x01),
    CHALLENGE(0x02),
    CHALLENGE_RESPONSE(0x03),
    CONNECT_ACCEPT(0x04),
    CONNECT_DENY(0x05),
    DISCONNECT(0x06),
    PING(0x10),
    PONG(0x11),
    INPUT(0x20),
    SNAPSHOT(0x30),
    SNAPSHOT_FRAGMENT(0x31),
    RELIABLE(0x40);

    private static final PacketType[] BY_CODE = new PacketType[256];

    static {
        for (PacketType type : values()) {
            if (BY_CODE[type.code] != null) {
                throw new ExceptionInInitializerError("Duplicate packet type code: " + type.code);
            }
            BY_CODE[type.code] = type;
        }
    }

    private final int code;

    PacketType(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    /** Повертає тип за кодом або {@code null}, якщо код невідомий (пакет слід відкинути). */
    public static PacketType fromCode(int code) {
        return (code < 0 || code > 255) ? null : BY_CODE[code];
    }
}
