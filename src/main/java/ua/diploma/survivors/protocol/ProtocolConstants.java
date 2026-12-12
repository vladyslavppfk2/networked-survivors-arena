package ua.diploma.survivors.protocol;

/**
 * Константи протоколу v1. Див. docs/NETWORK_PROTOCOL.md §1–2.
 * Мають збігатися з C#-реалізацією в Unity-клієнті.
 */
public final class ProtocolConstants {

    /** "SA" — перші два байти кожного пакета. */
    public static final int PROTOCOL_ID = 0x5341;

    /** Має збігатися з shared-protocol/PROTOCOL_VERSION. */
    public static final int PROTOCOL_VERSION = 1;

    /** Максимальний розмір UDP-датаграми разом із заголовком. */
    public static final int MAX_PACKET_SIZE = 1200;

    /** Розмір заголовка пакета в байтах. */
    public static final int HEADER_SIZE = 20;

    public static final int MAX_PAYLOAD_SIZE = MAX_PACKET_SIZE - HEADER_SIZE;

    /** Мінімальний розмір CONNECT_REQUEST (padding проти amplification-атак). */
    public static final int CONNECT_REQUEST_PADDED_SIZE = 1000;

    public static final int DEFAULT_SERVER_PORT = 7777;

    private ProtocolConstants() {
    }
}
