package ua.diploma.survivors.protocol.message;

import java.nio.ByteBuffer;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.packet.DisconnectReason;

/**
 * Повідомлення встановлення і розриву з'єднання (NETWORK_PROTOCOL.md §3.1–3.2).
 * Усі байт-вирівняні: вони рідкісні, і заощадити тут пару біт не варто складності.
 */
public final class HandshakeMessages {

    /** Connect token не може бути більшим — інакше CONNECT_REQUEST разом із ним не влізе в пакет. */
    public static final int MAX_TOKEN_SIZE = 512;
    public static final int COOKIE_SIZE = 24;

    private HandshakeMessages() {
    }

    /**
     * Перший пакет клієнта. Навмисно роздутий нулями до 1000 байт: сервер відповідає на нього
     * маленьким CHALLENGE, тож підробивши чужу адресу, зловмисник не зможе використати нас
     * як «підсилювач» трафіку (відповідь завжди менша за запит).
     */
    public record ConnectRequest(byte[] token) {
        public void write(ByteBuffer buf) {
            writeToken(buf, token);
            while (buf.position() < ProtocolConstants.CONNECT_REQUEST_PADDED_SIZE) {
                buf.put((byte) 0);
            }
        }

        public static ConnectRequest read(ByteBuffer buf) {
            return new ConnectRequest(readToken(buf));
        }
    }

    /** Відповідь сервера: «доведи, що ти справді сидиш на цій адресі». */
    public record Challenge(byte[] cookie) {
        public void write(ByteBuffer buf) {
            buf.put(cookie);
        }

        public static Challenge read(ByteBuffer buf) {
            return new Challenge(Payloads.bytes(buf, COOKIE_SIZE));
        }
    }

    /** Клієнт повертає cookie (отже, отримує пакети на свою адресу) і ще раз показує токен. */
    public record ChallengeResponse(byte[] cookie, byte[] token) {
        public void write(ByteBuffer buf) {
            buf.put(cookie);
            writeToken(buf, token);
        }

        public static ChallengeResponse read(ByteBuffer buf) {
            byte[] cookie = Payloads.bytes(buf, COOKIE_SIZE);
            return new ChallengeResponse(cookie, readToken(buf));
        }
    }

    /**
     * Сервер прийняв гравця. Тут усе, що клієнту треба знати, щоб почати грати:
     * хто він, як часто тікає сервер і які оптимізації реплікації ввімкнені
     * (від цього залежить, як декодувати снапшоти), яка карта.
     *
     * <p>Самої карти тут немає: вона є в клієнта. Хеш потрібен, щоб стара версія клієнта не грала
     * з невидимими стінами, а чесно сказала про це. Порожня назва — арена без перешкод.
     */
    public record ConnectAccept(
            int sessionKey,
            int clientIndex,
            int playerEntityId,
            int tickRate,
            int snapshotInterval,
            int serverTick,
            int replicationFlags,
            float arenaHalfSize,
            int mapHash,
            String mapName) {

        public void write(ByteBuffer buf) {
            buf.putInt(sessionKey);
            buf.put((byte) clientIndex);
            buf.putShort((short) playerEntityId);
            buf.put((byte) tickRate);
            buf.put((byte) snapshotInterval);
            buf.putInt(serverTick);
            buf.putShort((short) replicationFlags);
            buf.putFloat(arenaHalfSize);
            buf.putInt(mapHash);
            Payloads.putShortString(buf, mapName);
        }

        public static ConnectAccept read(ByteBuffer buf) {
            return new ConnectAccept(
                    Payloads.i32(buf),
                    Payloads.u8(buf),
                    Payloads.u16(buf),
                    Payloads.u8(buf),
                    Payloads.u8(buf),
                    Payloads.i32(buf),
                    Payloads.u16(buf),
                    Payloads.f32(buf),
                    Payloads.i32(buf),
                    Payloads.shortString(buf));
        }
    }

    /** CONNECT_DENY і DISCONNECT мають однаковий вміст — лише причину. */
    public record ReasonMessage(DisconnectReason reason) {
        public void write(ByteBuffer buf) {
            buf.put((byte) reason.code());
        }

        public static ReasonMessage read(ByteBuffer buf) {
            return new ReasonMessage(DisconnectReason.fromCode(Payloads.u8(buf)));
        }
    }

    private static void writeToken(ByteBuffer buf, byte[] token) {
        if (token.length == 0 || token.length > MAX_TOKEN_SIZE) {
            throw new IllegalArgumentException("token size " + token.length);
        }
        buf.putShort((short) token.length);
        buf.put(token);
    }

    private static byte[] readToken(ByteBuffer buf) {
        int length = Payloads.u16(buf);
        if (length == 0 || length > MAX_TOKEN_SIZE) {
            throw new ProtocolException("bad token length " + length);
        }
        return Payloads.bytes(buf, length);
    }
}
