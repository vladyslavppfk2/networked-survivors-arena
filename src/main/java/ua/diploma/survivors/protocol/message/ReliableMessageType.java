package ua.diploma.survivors.protocol.message;

/**
 * Коди типів надійних повідомлень (NETWORK_PROTOCOL.md §7).
 * Сервер → клієнт — від 0x01, клієнт → сервер — від 0x81, щоб у логах одразу було видно напрям.
 */
public final class ReliableMessageType {

    public static final int MATCH_STATE = 0x01;
    public static final int PLAYER_JOINED = 0x02;
    public static final int PLAYER_LEFT = 0x03;
    public static final int WAVE_STARTED = 0x04;
    public static final int LEVEL_UP_OFFER = 0x05;
    public static final int UPGRADE_APPLIED = 0x06;
    public static final int MATCH_END = 0x07;
    public static final int CHESTS = 0x08;
    public static final int CHEST_OPENED = 0x09;

    public static final int UPGRADE_CHOICE = 0x81;
    public static final int CLIENT_READY = 0x82;

    private ReliableMessageType() {
    }
}
