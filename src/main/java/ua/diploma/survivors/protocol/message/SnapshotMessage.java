package ua.diploma.survivors.protocol.message;

import java.util.List;

/**
 * Знімок світу, як його бачить клієнт (NETWORK_PROTOCOL.md §5): уже розібраний і, в delta-режимі,
 * доповнений даними з baseline. Кодування на дріт і назад — у {@code replication.SnapshotCodec}.
 *
 * <p>Нижче — формат часів Phase 4–5, коли був лише режим {@code full}. Актуальний формат
 * (з квантизацією, delta і подіями перед сутностями) описано в {@code SnapshotCodec}.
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
}
