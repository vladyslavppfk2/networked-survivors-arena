package ua.diploma.survivors.protocol.token;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import ua.diploma.survivors.protocol.Gear;
import ua.diploma.survivors.protocol.Loadout;
import ua.diploma.survivors.protocol.packet.DisconnectReason;

/**
 * Кодування, підпис і перевірка {@link ConnectToken}.
 *
 * <p>Формат: тіло токена (поля по черзі, little-endian) + 64 байти підпису Ed25519 над тілом.
 * Ed25519 вбудований у JDK з 15-ї версії, тож жодних сторонніх криптобібліотек не треба.
 *
 * <p>Порядок перевірки важливий: спершу підпис і лише потім вміст. Поки підпис не перевірено,
 * будь-яке поле токена — це просто байти від незнайомця.
 */
public final class ConnectTokens {

    public static final int SIGNATURE_SIZE = 64;
    private static final int VERSION = 4;
    private static final String ALGORITHM = "Ed25519";

    private ConnectTokens() {
    }

    public static byte[] sign(ConnectToken token, PrivateKey key) {
        byte[] body = encodeBody(token);
        try {
            Signature signer = Signature.getInstance(ALGORITHM);
            signer.initSign(key);
            signer.update(body);
            byte[] signature = signer.sign();
            byte[] out = Arrays.copyOf(body, body.length + SIGNATURE_SIZE);
            System.arraycopy(signature, 0, out, body.length, SIGNATURE_SIZE);
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot sign connect token", e);
        }
    }

    /**
     * Перевіряє підпис, строк дії і те, що власник токена є в roster.
     *
     * @param nowMillis поточний час (параметром — щоб тести могли «перемотати» годинник)
     */
    public static ConnectToken verify(byte[] signed, PublicKey key, long nowMillis) throws TokenException {
        if (signed.length <= SIGNATURE_SIZE) {
            throw new TokenException(DisconnectReason.INVALID_TOKEN, "token too short");
        }
        int bodyLength = signed.length - SIGNATURE_SIZE;
        try {
            Signature verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(key);
            verifier.update(signed, 0, bodyLength);
            if (!verifier.verify(signed, bodyLength, SIGNATURE_SIZE)) {
                throw new TokenException(DisconnectReason.INVALID_TOKEN, "bad signature");
            }
        } catch (GeneralSecurityException e) {
            throw new TokenException(DisconnectReason.INVALID_TOKEN, "signature check failed: " + e.getMessage());
        }

        ConnectToken token = decodeBody(signed, bodyLength);
        if (nowMillis >= token.expiresAtMillis()) {
            throw new TokenException(DisconnectReason.TOKEN_EXPIRED, "token expired");
        }
        if (token.rosterIndex() < 0) {
            throw new TokenException(DisconnectReason.NOT_IN_ROSTER, "user is not in the match roster");
        }
        return token;
    }

    static byte[] encodeBody(ConnectToken t) {
        byte[] name = t.displayName().getBytes(StandardCharsets.UTF_8);
        if (name.length > ConnectToken.MAX_DISPLAY_NAME_BYTES) {
            throw new IllegalArgumentException("display name too long");
        }
        ByteBuffer buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) VERSION);
        putUuid(buf, t.matchId());
        putUuid(buf, t.userId());
        buf.put((byte) name.length).put(name);
        buf.put((byte) t.loadout().hero().id());
        buf.put((byte) Gear.idOf(t.loadout().weapon()));
        buf.put((byte) Gear.idOf(t.loadout().amulet()));
        buf.putShort((short) t.loadout().talents());
        buf.put((byte) t.roster().size());
        t.roster().forEach(id -> putUuid(buf, id));
        buf.putLong(t.issuedAtMillis());
        buf.putLong(t.expiresAtMillis());
        buf.put(t.nonce());
        return Arrays.copyOf(buf.array(), buf.position());
    }

    private static ConnectToken decodeBody(byte[] data, int length) throws TokenException {
        // Сюди ми потрапляємо лише з валідним підписом, тобто токен зробив наш backend.
        // Але захищатися від кривого формату все одно варто (наприклад, різні версії backend і сервера).
        try {
            ByteBuffer buf = ByteBuffer.wrap(data, 0, length).order(ByteOrder.LITTLE_ENDIAN);
            if (Byte.toUnsignedInt(buf.get()) != VERSION) {
                throw new TokenException(DisconnectReason.INVALID_TOKEN, "unsupported token version");
            }
            UUID matchId = getUuid(buf);
            UUID userId = getUuid(buf);
            byte[] name = new byte[Byte.toUnsignedInt(buf.get())];
            buf.get(name);
            Loadout loadout = Loadout.byIds(Byte.toUnsignedInt(buf.get()), Byte.toUnsignedInt(buf.get()),
                    Byte.toUnsignedInt(buf.get()), Short.toUnsignedInt(buf.getShort()));
            int rosterSize = Byte.toUnsignedInt(buf.get());
            List<UUID> roster = new ArrayList<>(rosterSize);
            for (int i = 0; i < rosterSize; i++) {
                roster.add(getUuid(buf));
            }
            long issuedAt = buf.getLong();
            long expiresAt = buf.getLong();
            byte[] nonce = new byte[ConnectToken.NONCE_SIZE];
            buf.get(nonce);
            if (buf.hasRemaining()) {
                throw new TokenException(DisconnectReason.INVALID_TOKEN, "trailing bytes in token");
            }
            return new ConnectToken(matchId, userId, new String(name, StandardCharsets.UTF_8), loadout, roster,
                    issuedAt, expiresAt, nonce);
        } catch (BufferUnderflowException | IllegalArgumentException e) {
            throw new TokenException(DisconnectReason.INVALID_TOKEN, "malformed token");
        }
    }

    private static void putUuid(ByteBuffer buf, UUID id) {
        buf.putLong(id.getMostSignificantBits());
        buf.putLong(id.getLeastSignificantBits());
    }

    private static UUID getUuid(ByteBuffer buf) {
        return new UUID(buf.getLong(), buf.getLong());
    }
}
