package ua.diploma.survivors.protocol.message;

import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.bits.BitReader;
import ua.diploma.survivors.protocol.bits.BitWriter;

/**
 * Одноразові ігрові факти із секції подій снапшота (NETWORK_PROTOCOL.md §6).
 *
 * <p>На відміну від стану сутностей, подію не можна «пропустити й узяти з наступного снапшота»:
 * якщо загубився спалах удару — гравець його просто не побачить. Тому сервер повторює кожну
 * подію в усіх снапшотах, доки клієнт не підтвердить, що отримав хоч один із них.
 *
 * <p>Кожна подія на дроті — 4 біти типу + поля. Коди 1–2 зарезервовані за подіями снарядів
 * для режиму {@code projectiles: events} (Phase 6).
 */
public sealed interface GameEvent {

    int TYPE_BITS = 4;
    int TYPE_HIT = 3;
    int TYPE_PLAYER_DOWNED = 4;
    int TYPE_PLAYER_REVIVED = 5;
    int TYPE_ENEMY_KILLED = 6;
    int TYPE_PLAYER_DIED = 7;
    int TYPE_HITSCAN = 8;

    /** Довжина променя hitscan кодується з кроком 5 см у 10 бітах — до 51 м. */
    float HITSCAN_LENGTH_STEP = 0.05f;

    /** Найбільша шкода, яку вміщує поле HIT; більша обрізається (це лише цифра над головою). */
    int MAX_DAMAGE = 4095;

    /** Хтось отримав шкоду. Суто косметична: hp і так приходить у стані сутності. */
    record Hit(boolean targetIsPlayer, int targetId, int damage, boolean crit) implements GameEvent {
        public Hit {
            damage = Math.min(Math.max(damage, 0), MAX_DAMAGE);
        }
    }

    /** Ворог у слоті {@code enemySlot} загинув від гравця {@code killerIndex}. */
    record EnemyKilled(int enemySlot, int killerIndex) implements GameEvent {
    }

    record PlayerDowned(int clientIndex) implements GameEvent {
    }

    /** Знову на ногах: товариш підняв або почалась нова хвиля (для тих, хто загинув). */
    record PlayerRevived(int clientIndex) implements GameEvent {
    }

    /** Ніхто не підняв вчасно — гравець вибув до початку наступної хвилі. */
    record PlayerDied(int clientIndex) implements GameEvent {
    }

    /**
     * Постріл миттєвої зброї (лазер). Снаряда немає, тож іншим гравцям треба окремо сказати,
     * звідки і куди намалювати промінь. Початок — позиція стрільця в цьому ж снапшоті.
     */
    record Hitscan(int ownerIndex, int aimAngle, float length) implements GameEvent {
    }

    default void write(BitWriter w) {
        switch (this) {
            case Hit hit -> {
                w.writeUnsigned(TYPE_HIT, TYPE_BITS);
                w.writeBool(hit.targetIsPlayer());
                w.writeUnsigned(hit.targetId(), 16);
                w.writeUnsigned(hit.damage(), 12);
                w.writeBool(hit.crit());
            }
            case EnemyKilled killed -> {
                w.writeUnsigned(TYPE_ENEMY_KILLED, TYPE_BITS);
                w.writeUnsigned(killed.enemySlot(), 16);
                w.writeUnsigned(killed.killerIndex(), 2);
            }
            case PlayerDowned downed -> {
                w.writeUnsigned(TYPE_PLAYER_DOWNED, TYPE_BITS);
                w.writeUnsigned(downed.clientIndex(), 2);
            }
            case PlayerRevived revived -> {
                w.writeUnsigned(TYPE_PLAYER_REVIVED, TYPE_BITS);
                w.writeUnsigned(revived.clientIndex(), 2);
            }
            case PlayerDied died -> {
                w.writeUnsigned(TYPE_PLAYER_DIED, TYPE_BITS);
                w.writeUnsigned(died.clientIndex(), 2);
            }
            case Hitscan shot -> {
                w.writeUnsigned(TYPE_HITSCAN, TYPE_BITS);
                w.writeUnsigned(shot.ownerIndex(), 2);
                w.writeUnsigned(shot.aimAngle(), InputCommand.AIM_BITS);
                w.writeUnsigned(Math.min(1023, Math.round(shot.length() / HITSCAN_LENGTH_STEP)), 10);
            }
        }
    }

    static GameEvent read(BitReader r) {
        int type = r.readBits(TYPE_BITS);
        return switch (type) {
            case TYPE_HIT -> new Hit(r.readBool(), r.readBits(16), r.readBits(12), r.readBool());
            case TYPE_ENEMY_KILLED -> new EnemyKilled(r.readBits(16), r.readBits(2));
            case TYPE_PLAYER_DOWNED -> new PlayerDowned(r.readBits(2));
            case TYPE_PLAYER_REVIVED -> new PlayerRevived(r.readBits(2));
            case TYPE_PLAYER_DIED -> new PlayerDied(r.readBits(2));
            case TYPE_HITSCAN -> new Hitscan(r.readBits(2), r.readBits(InputCommand.AIM_BITS),
                    r.readBits(10) * HITSCAN_LENGTH_STEP);
            // Невідомий тип не можна «перестрибнути» — ми не знаємо його довжини.
            // Тому весь снапшот вважаємо зіпсованим.
            default -> throw new ProtocolException("unknown event type " + type);
        };
    }
}
