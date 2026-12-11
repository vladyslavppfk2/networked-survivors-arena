package ua.diploma.survivors.protocol.message;

import java.util.ArrayList;
import java.util.List;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.bits.BitReader;
import ua.diploma.survivors.protocol.bits.BitWriter;
import ua.diploma.survivors.protocol.bits.IndexDelta;

/**
 * Знімок світу для одного клієнта (NETWORK_PROTOCOL.md §5), базовий режим {@code full}.
 *
 * <pre>
 * заголовок:  serverTick 32 | baselineTick 32 | lastProcessedInput 32 | eventFrom 16
 * гравці:     count 3  × { clientIndex 2, entityId 16, pos/vel float32 ×4, aim 12, hp 10, maxHp 10, state 3,
 *                          level 6, xp 16, xpToNext 16 }
 * вороги:     count 16 × { indexDelta, op 2, generation 6, archetype 4, pos float32 ×2, heading float32, hp 16 }
 * снаряди:    count 16 × { indexDelta, op 2, generation 6, archetype 4, pos float32 ×2, heading float32 }
 * кристали:   count 16 × { indexDelta, op 2, generation 6, value 4, pos float32 ×2 }
 * події:      count 8  × GameEvent (номери eventFrom, eventFrom+1, …)
 * </pre>
 *
 * <p>У режимі {@code full} кожен снапшот — це весь світ, тому всі записи мають операцію
 * {@code FULL}, а сутність, якої в снапшоті немає, для клієнта зникла. Операції
 * SPAWN/UPDATE/DESPAWN з'являться разом із delta compression у Phase 6 — формат під них
 * уже закладено полем {@code op}.
 *
 * <p>Тут ще немає квантування: координати — float32. Саме цей «наївний» варіант
 * і буде базовою лінією в експериментах з трафіком.
 */
public record SnapshotMessage(
        int serverTick,
        int baselineTick,
        int lastProcessedInput,
        int eventFrom,
        List<PlayerState> players,
        List<EnemyState> enemies,
        List<ProjectileState> projectiles,
        List<PickupState> pickups,
        List<GameEvent> events) {

    public static final int MAX_PLAYERS = 4;
    public static final int MAX_EVENTS = 255;
    public static final int MAX_ENTITIES = 0xFFFF;

    /** Код операції запису сутності (§5.3). Поки використовується лише FULL. */
    public static final int OP_FULL = 0b11;
    public static final int GENERATION_BITS = 6;
    public static final int ARCHETYPE_BITS = 4;

    public SnapshotMessage {
        if (players.size() > MAX_PLAYERS) {
            throw new IllegalArgumentException("too many players");
        }
        if (enemies.size() > MAX_ENTITIES || projectiles.size() > MAX_ENTITIES || pickups.size() > MAX_ENTITIES) {
            throw new IllegalArgumentException("too many entities");
        }
        if (events.size() > MAX_EVENTS) {
            throw new IllegalArgumentException("too many events");
        }
        players = List.copyOf(players);
        enemies = List.copyOf(enemies);
        projectiles = List.copyOf(projectiles);
        pickups = List.copyOf(pickups);
        events = List.copyOf(events);
    }

    /**
     * Стан гравця.
     *
     * @param hp       0..1023
     * @param maxHp    0..1023 — росте з апгрейдом MAX_HP, тож клієнт не може вважати його сталим
     * @param state    див. {@link #STATE_ALIVE} і далі; 3 біти — із запасом на майбутні стани
     * @param level    рівень персонажа 1..63
     * @param xp       досвід, набраний на поточному рівні
     * @param xpToNext скільки досвіду треба до наступного рівня
     */
    public record PlayerState(
            int clientIndex,
            int entityId,
            float posX,
            float posY,
            float velX,
            float velY,
            int aimAngle,
            int hp,
            int maxHp,
            int state,
            int level,
            int xp,
            int xpToNext) {

        public static final int STATE_ALIVE = 0;
        public static final int STATE_DOWNED = 1;
        public static final int STATE_DEAD = 2;
    }

    /**
     * Стан ворога.
     *
     * @param slot       індекс слота у сховищі ворогів — це і є його id на дроті
     * @param generation покоління слота (6 біт): відрізняє нового ворога від загиблого в тому ж слоті
     * @param heading    куди дивиться, радіани
     * @param hpFraction частка здоров'я 0..1 — клієнту для смужки HP цього досить
     */
    public record EnemyState(int slot, int generation, int archetype,
                             float posX, float posY, float heading, float hpFraction) {
    }

    /** Стан снаряда. Швидкість клієнт знає з архетипу, напрямок — з {@code heading}. */
    public record ProjectileState(int slot, int generation, int archetype,
                                  float posX, float posY, float heading) {
    }

    /** Кристал досвіду на землі. Нерухомий; {@code value} — скільки XP дасть (1..15). */
    public record PickupState(int slot, int generation, int value, float posX, float posY) {
    }

    public void write(BitWriter w) {
        w.writeBits(serverTick, 32);
        w.writeBits(baselineTick, 32);
        w.writeBits(lastProcessedInput, 32);
        w.writeUnsigned(eventFrom, 16);

        w.writeUnsigned(players.size(), 3);
        for (PlayerState p : players) {
            w.writeUnsigned(p.clientIndex(), 2);
            w.writeUnsigned(p.entityId(), 16);
            w.writeFloat(p.posX());
            w.writeFloat(p.posY());
            w.writeFloat(p.velX());
            w.writeFloat(p.velY());
            w.writeUnsigned(p.aimAngle(), InputCommand.AIM_BITS);
            w.writeUnsigned(p.hp(), 10);
            w.writeUnsigned(p.maxHp(), 10);
            w.writeUnsigned(p.state(), 3);
            w.writeUnsigned(p.level(), 6);
            w.writeUnsigned(p.xp(), 16);
            w.writeUnsigned(p.xpToNext(), 16);
        }

        w.writeUnsigned(enemies.size(), 16);
        int previous = IndexDelta.START;
        for (EnemyState e : enemies) {
            IndexDelta.write(w, previous, e.slot());
            previous = e.slot();
            w.writeUnsigned(OP_FULL, 2);
            w.writeUnsigned(e.generation(), GENERATION_BITS);
            w.writeUnsigned(e.archetype(), ARCHETYPE_BITS);
            w.writeFloat(e.posX());
            w.writeFloat(e.posY());
            w.writeFloat(e.heading());
            w.writeUnsigned(Math.round(Math.clamp(e.hpFraction(), 0f, 1f) * 0xFFFF), 16);
        }

        w.writeUnsigned(projectiles.size(), 16);
        previous = IndexDelta.START;
        for (ProjectileState p : projectiles) {
            IndexDelta.write(w, previous, p.slot());
            previous = p.slot();
            w.writeUnsigned(OP_FULL, 2);
            w.writeUnsigned(p.generation(), GENERATION_BITS);
            w.writeUnsigned(p.archetype(), ARCHETYPE_BITS);
            w.writeFloat(p.posX());
            w.writeFloat(p.posY());
            w.writeFloat(p.heading());
        }

        w.writeUnsigned(pickups.size(), 16);
        previous = IndexDelta.START;
        for (PickupState p : pickups) {
            IndexDelta.write(w, previous, p.slot());
            previous = p.slot();
            w.writeUnsigned(OP_FULL, 2);
            w.writeUnsigned(p.generation(), GENERATION_BITS);
            w.writeUnsigned(p.value(), 4);
            w.writeFloat(p.posX());
            w.writeFloat(p.posY());
        }

        w.writeUnsigned(events.size(), 8);
        for (GameEvent event : events) {
            event.write(w);
        }
    }

    public static SnapshotMessage read(BitReader r) {
        int serverTick = r.readBits(32);
        int baselineTick = r.readBits(32);
        int lastProcessedInput = r.readBits(32);
        int eventFrom = r.readBits(16);

        int playerCount = r.readBits(3);
        if (playerCount > MAX_PLAYERS) {
            throw new ProtocolException("bad player count " + playerCount);
        }
        List<PlayerState> players = new ArrayList<>(playerCount);
        for (int i = 0; i < playerCount; i++) {
            players.add(new PlayerState(
                    r.readBits(2),
                    r.readBits(16),
                    r.readFloat(),
                    r.readFloat(),
                    r.readFloat(),
                    r.readFloat(),
                    r.readBits(InputCommand.AIM_BITS),
                    r.readBits(10),
                    r.readBits(10),
                    r.readBits(3),
                    r.readBits(6),
                    r.readBits(16),
                    r.readBits(16)));
        }

        int enemyCount = r.readBits(16);
        List<EnemyState> enemies = new ArrayList<>(enemyCount);
        int previous = IndexDelta.START;
        for (int i = 0; i < enemyCount; i++) {
            int slot = IndexDelta.read(r, previous);
            previous = slot;
            requireFullOp(r.readBits(2));
            enemies.add(new EnemyState(slot,
                    r.readBits(GENERATION_BITS),
                    r.readBits(ARCHETYPE_BITS),
                    r.readFloat(),
                    r.readFloat(),
                    r.readFloat(),
                    r.readBits(16) / (float) 0xFFFF));
        }

        int projectileCount = r.readBits(16);
        List<ProjectileState> projectiles = new ArrayList<>(projectileCount);
        previous = IndexDelta.START;
        for (int i = 0; i < projectileCount; i++) {
            int slot = IndexDelta.read(r, previous);
            previous = slot;
            requireFullOp(r.readBits(2));
            projectiles.add(new ProjectileState(slot,
                    r.readBits(GENERATION_BITS),
                    r.readBits(ARCHETYPE_BITS),
                    r.readFloat(),
                    r.readFloat(),
                    r.readFloat()));
        }

        int pickupCount = r.readBits(16);
        List<PickupState> pickups = new ArrayList<>(pickupCount);
        previous = IndexDelta.START;
        for (int i = 0; i < pickupCount; i++) {
            int slot = IndexDelta.read(r, previous);
            previous = slot;
            requireFullOp(r.readBits(2));
            pickups.add(new PickupState(slot, r.readBits(GENERATION_BITS), r.readBits(4), r.readFloat(), r.readFloat()));
        }

        int eventCount = r.readBits(8);
        List<GameEvent> events = new ArrayList<>(eventCount);
        for (int i = 0; i < eventCount; i++) {
            events.add(GameEvent.read(r));
        }
        return new SnapshotMessage(serverTick, baselineTick, lastProcessedInput, eventFrom,
                players, enemies, projectiles, pickups, events);
    }

    private static void requireFullOp(int op) {
        if (op != OP_FULL) {
            // Delta-операції з'являться в Phase 6; до того вони означають зіпсований або чужий пакет.
            throw new ProtocolException("entity op " + op + " is not supported in full mode");
        }
    }
}
