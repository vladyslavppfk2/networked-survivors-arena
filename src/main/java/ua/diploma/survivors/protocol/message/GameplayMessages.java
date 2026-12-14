package ua.diploma.survivors.protocol.message;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import ua.diploma.survivors.protocol.ProtocolException;

/**
 * Надійні повідомлення геймплею (NETWORK_PROTOCOL.md §7): хвилі, рівні й апгрейди, кінець матчу.
 *
 * <p>Усе це — рідкісні, але важливі факти: загублений {@code LEVEL_UP_OFFER} означав би, що
 * гравець ніколи не отримає апгрейд. Тому вони йдуть надійним каналом, а не в снапшоті.
 * Формат — звичайні байти little-endian, без бітового пакування: повідомлень мало, і економити
 * на них біти немає сенсу.
 */
public final class GameplayMessages {

    /** Скільки варіантів апгрейду пропонуємо за раз. */
    public static final int OFFER_SIZE = 3;

    private GameplayMessages() {
    }

    /** {@code WAVE_STARTED}: почалась хвиля номер {@code waveNumber} (з 1). */
    public record WaveStarted(int waveNumber, int startTick) {
        public byte[] encode() {
            return buffer(6).putShort((short) waveNumber).putInt(startTick).array();
        }

        public static WaveStarted decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            return new WaveStarted(Payloads.u16(buf), Payloads.i32(buf));
        }
    }

    /**
     * {@code LEVEL_UP_OFFER}: гравець отримав рівень і обирає один з трьох апгрейдів.
     * Гра при цьому не ставиться на паузу — у кооперативі пауза для одного зупинила б усіх.
     */
    public record LevelUpOffer(int offerId, List<Integer> upgradeIds) {
        public LevelUpOffer {
            if (upgradeIds.size() != OFFER_SIZE) {
                throw new IllegalArgumentException("offer must contain " + OFFER_SIZE + " upgrades");
            }
            upgradeIds = List.copyOf(upgradeIds);
        }

        public byte[] encode() {
            ByteBuffer buf = buffer(2 + 2 * OFFER_SIZE).putShort((short) offerId);
            for (int id : upgradeIds) {
                buf.putShort((short) id);
            }
            return buf.array();
        }

        public static LevelUpOffer decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            int offerId = Payloads.u16(buf);
            List<Integer> ids = new ArrayList<>(OFFER_SIZE);
            for (int i = 0; i < OFFER_SIZE; i++) {
                ids.add(Payloads.u16(buf));
            }
            return new LevelUpOffer(offerId, ids);
        }
    }

    /**
     * {@code UPGRADE_APPLIED}: гравець {@code clientIndex} взяв апгрейд. Розсилається всім:
     * інші гравці мають знати, наприклад, що в товариша з'явилась аура, щоб її намалювати.
     */
    public record UpgradeApplied(int clientIndex, int upgradeId, int newLevel) {
        public byte[] encode() {
            return buffer(4).put((byte) clientIndex).putShort((short) upgradeId).put((byte) newLevel).array();
        }

        public static UpgradeApplied decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            return new UpgradeApplied(Payloads.u8(buf), Payloads.u16(buf), Payloads.u8(buf));
        }
    }

    /** {@code UPGRADE_CHOICE} (клієнт → сервер): відповідь на пропозицію {@code offerId}. */
    public record UpgradeChoice(int offerId, int choiceIndex) {
        public byte[] encode() {
            return buffer(3).putShort((short) offerId).put((byte) choiceIndex).array();
        }

        public static UpgradeChoice decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            return new UpgradeChoice(Payloads.u16(buf), Payloads.u8(buf));
        }
    }

    /**
     * {@code CHESTS}: де зараз стоять сундуки. Біт i — i-те місце на карті; самі місця клієнт знає
     * з карти. Завжди повний набір, а не зміна: так повідомлення годиться і тому, хто щойно зайшов.
     */
    public record Chests(int mask) {
        public byte[] encode() {
            return buffer(4).putInt(mask).array();
        }

        public static Chests decode(byte[] data) {
            return new Chests(Payloads.i32(wrap(data)));
        }
    }

    /** Що ще лежить у сундуку, крім золота. Діє на всю живу команду, тож через сундук не сваряться. */
    public enum ChestBonus { HEAL, EXPERIENCE, FURY }

    /** {@code CHEST_OPENED}: гравець {@code clientIndex} відкрив сундук на місці {@code spot}. */
    public record ChestOpened(int spot, int clientIndex, int gold, ChestBonus bonus) {
        public byte[] encode() {
            return buffer(5).put((byte) spot).put((byte) clientIndex).putShort((short) gold)
                    .put((byte) bonus.ordinal()).array();
        }

        public static ChestOpened decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            return new ChestOpened(Payloads.u8(buf), Payloads.u8(buf), Payloads.u16(buf),
                    enumAt(ChestBonus.values(), Payloads.u8(buf)));
        }
    }

    public enum Outcome { VICTORY, DEFEAT, ABORTED }

    /** Чим закінчився матч для конкретного гравця (значення збігаються з DATABASE.md). */
    public enum FinalStatus { SURVIVED, DIED, DISCONNECTED, UNKNOWN }

    /** Підсумок одного гравця для екрана результатів і звіту в backend. */
    public record PlayerResult(
            int clientIndex,
            int kills,
            long damageDealt,
            long damageReceived,
            int experienceGained,
            int level,
            long survivalTimeMillis,
            FinalStatus finalStatus) {
    }

    /** {@code MATCH_END}: матч завершено, далі лише екран результатів. */
    public record MatchEnd(
            Outcome outcome,
            int wavesReached,
            long durationMillis,
            int totalEnemiesKilled,
            int totalEnemiesSpawned,
            int chestGold,
            List<PlayerResult> players) {

        public MatchEnd {
            players = List.copyOf(players);
        }

        public byte[] encode() {
            ByteBuffer buf = buffer(1 + 2 + 8 + 4 + 4 + 4 + 1 + players.size() * (1 + 4 + 8 + 8 + 4 + 1 + 8 + 1));
            buf.put((byte) outcome.ordinal())
                    .putShort((short) wavesReached)
                    .putLong(durationMillis)
                    .putInt(totalEnemiesKilled)
                    .putInt(totalEnemiesSpawned)
                    .putInt(chestGold)
                    .put((byte) players.size());
            for (PlayerResult p : players) {
                buf.put((byte) p.clientIndex())
                        .putInt(p.kills())
                        .putLong(p.damageDealt())
                        .putLong(p.damageReceived())
                        .putInt(p.experienceGained())
                        .put((byte) p.level())
                        .putLong(p.survivalTimeMillis())
                        .put((byte) p.finalStatus().ordinal());
            }
            return buf.array();
        }

        public static MatchEnd decode(byte[] data) {
            ByteBuffer buf = wrap(data);
            Outcome outcome = enumAt(Outcome.values(), Payloads.u8(buf));
            int waves = Payloads.u16(buf);
            long duration = Payloads.i64(buf);
            int killed = Payloads.i32(buf);
            int spawned = Payloads.i32(buf);
            int chestGold = Payloads.i32(buf);
            int count = Payloads.u8(buf);
            List<PlayerResult> players = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                players.add(new PlayerResult(
                        Payloads.u8(buf),
                        Payloads.i32(buf),
                        Payloads.i64(buf),
                        Payloads.i64(buf),
                        Payloads.i32(buf),
                        Payloads.u8(buf),
                        Payloads.i64(buf),
                        enumAt(FinalStatus.values(), Payloads.u8(buf))));
            }
            return new MatchEnd(outcome, waves, duration, killed, spawned, chestGold, players);
        }
    }

    private static <E> E enumAt(E[] values, int ordinal) {
        if (ordinal >= values.length) {
            throw new ProtocolException("unknown enum value " + ordinal);
        }
        return values[ordinal];
    }

    private static ByteBuffer buffer(int capacity) {
        return ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static ByteBuffer wrap(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }
}
