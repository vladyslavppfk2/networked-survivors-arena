package ua.diploma.survivors.protocol.message;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.ProtocolException;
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

    /**
     * Хто є в матчі. Кожен отримує таке повідомлення і про себе: звідти клієнт знає свого героя
     * і швидкість. Швидкість передаємо числом, щоб таблиця балансу була лише на сервері, —
     * інакше, змінивши її тут і забувши в C#, ми зламали б prediction.
     *
     * @param moveSpeed швидкість героя без апгрейдів, м/с
     */
    public record PlayerJoined(int clientIndex, Hero hero, float moveSpeed, String displayName) {
        public byte[] encode() {
            ByteBuffer buf = buffer(7 + 255);
            buf.put((byte) clientIndex).put((byte) hero.id()).putFloat(moveSpeed);
            Payloads.putShortString(buf, displayName);
            return trimmed(buf);
        }

        public static PlayerJoined decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            return new PlayerJoined(Payloads.u8(buf), readHero(buf), Payloads.f32(buf), Payloads.shortString(buf));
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

    private static Hero readHero(ByteBuffer buf) {
        try {
            return Hero.byId(Payloads.u8(buf));
        } catch (IllegalArgumentException e) {
            throw new ProtocolException(e.getMessage());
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
