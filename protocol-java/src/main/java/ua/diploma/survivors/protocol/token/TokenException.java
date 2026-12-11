package ua.diploma.survivors.protocol.token;

import ua.diploma.survivors.protocol.packet.DisconnectReason;

/** Токен не пройшов перевірку. {@link #reason()} піде клієнту в CONNECT_DENY. */
public final class TokenException extends Exception {

    private final DisconnectReason reason;

    public TokenException(DisconnectReason reason, String message) {
        super(message, null, false, false);
        this.reason = reason;
    }

    public DisconnectReason reason() {
        return reason;
    }
}
