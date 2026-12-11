package ua.diploma.survivors.protocol.message;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import ua.diploma.survivors.protocol.packet.DisconnectReason;

/**
 * Вміст надійних повідомлень про життєвий цикл матчу. Кожне вміє перетворитися на байти
 * для {@link ReliableMessage#data()} і назад.
 */
public final class LifecycleMessages {

    private LifecycleMessages() {
    }

    public enum MatchPhase { WAITING_FOR_PLAYERS, COUNTDOWN, RUNNING, ENDED }

    public record MatchState(MatchPhase phase, int phaseStartTick) {
        public byte[] encode() {
            return buffer(5).put((byte) phase.ordinal()).putInt(phaseStartTick).array();
        }

        public static MatchState decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            int phase = Payloads.u8(buf);
            MatchPhase[] phases = MatchPhase.values();
            return new MatchState(phase < phases.length ? phases[phase] : MatchPhase.WAITING_FOR_PLAYERS, Payloads.i32(buf));
        }
    }

    public record PlayerJoined(int clientIndex, String displayName) {
        public byte[] encode() {
            ByteBuffer buf = buffer(2 + 255);
            buf.put((byte) clientIndex);
            Payloads.putShortString(buf, displayName);
            return trimmed(buf);
        }

        public static PlayerJoined decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            return new PlayerJoined(Payloads.u8(buf), Payloads.shortString(buf));
        }
    }

    public record PlayerLeft(int clientIndex, DisconnectReason reason) {
        public byte[] encode() {
            return buffer(2).put((byte) clientIndex).put((byte) reason.code()).array();
        }

        public static PlayerLeft decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            return new PlayerLeft(Payloads.u8(buf), DisconnectReason.fromCode(Payloads.u8(buf)));
        }
    }

    private static ByteBuffer buffer(int capacity) {
        return ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static ByteBuffer wrap(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static byte[] trimmed(ByteBuffer buf) {
        byte[] out = new byte[buf.position()];
        buf.flip().get(out);
        return out;
    }
}
