package ua.diploma.survivors.protocol.message;

import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.packet.BitReader;
import ua.diploma.survivors.protocol.packet.BitWriter;
import ua.diploma.survivors.protocol.replication.Quantization;

/**
 * Одноразові ігрові факти із секції подій снапшота (NETWORK_PROTOCOL.md §6).
 *
 * <p>На відміну від стану сутностей, подію не можна «пропустити й узяти з наступного снапшота»:
 * якщо загубився спалах удару — гравець його просто не побачить. Тому сервер повторює кожну
 * подію в усіх снапшотах, доки клієнт не підтвердить, що отримав хоч один із них.
 *
 * <p>Кожна подія на дроті — 4 біти типу + поля. Коди 1–2 — події снарядів, сервер шле їх
 * лише в режимі {@code projectiles: events}.
 */
public sealed interface GameEvent {

    int TYPE_BITS = 4;
    int TYPE_PROJECTILE_SPAWN = 1;
    int TYPE_PROJECTILE_DESPAWN = 2;
    int TYPE_HIT = 3;
    int TYPE_PLAYER_DOWNED = 4;
    int TYPE_PLAYER_REVIVED = 5;
    int TYPE_ENEMY_KILLED = 6;
    int TYPE_PLAYER_DIED = 7;
    int TYPE_HITSCAN = 8;
    int TYPE_MELEE_SWING = 9;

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

    /**
     * Снаряд з'явився (режим {@code projectiles: events}). Далі клієнт сам веде його по прямій:
     * {@code позиція(t) = origin + напрямок × швидкість архетипу × (t − spawnTick) × dt}.
     * Сервер заздалегідь «прив'язує» origin до сітки 1/64 м, а напрямок — до 4096 кроків,
     * тож квантизація тут нічого не спотворює: клієнт стартує з точно тієї ж точки.
     *
     * <p>Розмір — ~110 біт один раз за життя снаряда, замість ~50 біт у кожному снапшоті
     * весь час, поки він летить. Саме це порівнює експеримент.
     */
    record ProjectileSpawned(int slot, int generation, int archetype, float originX, float originY,
                             int direction, int spawnTick, int ownerIndex) implements GameEvent {
    }

    /** Снаряд зник: {@code reason} 0 — влучив, 1 — згас (дальність), 2 — вилетів за арену, 3 — стіна. */
    record ProjectileDespawned(int slot, int reason) implements GameEvent {
        public static final int HIT = 0;
        public static final int EXPIRED = 1;
        public static final int OUT_OF_ARENA = 2;
        public static final int WALL = 3;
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

    /**
     * Змах зброєю ближнього бою. Кого зачепило, видно з подій HIT; ця потрібна, щоб намалювати
     * сам змах, навіть якщо він прийшовся в порожнечу.
     */
    record MeleeSwing(int ownerIndex, int aimAngle) implements GameEvent {
    }

    default void write(BitWriter w) {
        switch (this) {
            case ProjectileSpawned p -> {
                w.writeUnsigned(TYPE_PROJECTILE_SPAWN, TYPE_BITS);
                w.writeUnsigned(p.slot(), 16);
                w.writeUnsigned(p.generation(), 6);
                w.writeUnsigned(p.archetype(), 4);
                w.writeUnsigned(Quantization.quantizePosition(p.originX()), Quantization.POSITION_BITS);
                w.writeUnsigned(Quantization.quantizePosition(p.originY()), Quantization.POSITION_BITS);
                w.writeUnsigned(p.direction(), InputCommand.AIM_BITS);
                w.writeBits(p.spawnTick(), 32);
                w.writeUnsigned(p.ownerIndex(), 2);
            }
            case ProjectileDespawned p -> {
                w.writeUnsigned(TYPE_PROJECTILE_DESPAWN, TYPE_BITS);
                w.writeUnsigned(p.slot(), 16);
                w.writeUnsigned(p.reason(), 2);
            }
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
            case MeleeSwing swing -> {
                w.writeUnsigned(TYPE_MELEE_SWING, TYPE_BITS);
                w.writeUnsigned(swing.ownerIndex(), 2);
                w.writeUnsigned(swing.aimAngle(), InputCommand.AIM_BITS);
            }
        }
    }

    static GameEvent read(BitReader r) {
        int type = r.readBits(TYPE_BITS);
        return switch (type) {
            case TYPE_PROJECTILE_SPAWN -> new ProjectileSpawned(r.readBits(16), r.readBits(6), r.readBits(4),
                    Quantization.dequantizePosition(r.readBits(Quantization.POSITION_BITS)),
                    Quantization.dequantizePosition(r.readBits(Quantization.POSITION_BITS)),
                    r.readBits(InputCommand.AIM_BITS), r.readBits(32), r.readBits(2));
            case TYPE_PROJECTILE_DESPAWN -> new ProjectileDespawned(r.readBits(16), r.readBits(2));
            case TYPE_HIT -> new Hit(r.readBool(), r.readBits(16), r.readBits(12), r.readBool());
            case TYPE_ENEMY_KILLED -> new EnemyKilled(r.readBits(16), r.readBits(2));
            case TYPE_PLAYER_DOWNED -> new PlayerDowned(r.readBits(2));
            case TYPE_PLAYER_REVIVED -> new PlayerRevived(r.readBits(2));
            case TYPE_PLAYER_DIED -> new PlayerDied(r.readBits(2));
            case TYPE_HITSCAN -> new Hitscan(r.readBits(2), r.readBits(InputCommand.AIM_BITS),
                    r.readBits(10) * HITSCAN_LENGTH_STEP);
            case TYPE_MELEE_SWING -> new MeleeSwing(r.readBits(2), r.readBits(InputCommand.AIM_BITS));
            // Невідомий тип не можна «перестрибнути» — ми не знаємо його довжини.
            // Тому весь снапшот вважаємо зіпсованим.
            default -> throw new ProtocolException("unknown event type " + type);
        };
    }
}
