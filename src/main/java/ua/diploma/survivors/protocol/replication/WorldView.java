package ua.diploma.survivors.protocol.replication;

import java.util.ArrayList;
import java.util.List;
import ua.diploma.survivors.protocol.message.SnapshotMessage.EnemyState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PickupState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.ProjectileState;

/**
 * Вид світу в дротових значеннях: вороги, снаряди, кристали (§5.5, {@code ClientView}).
 *
 * <p>Сервер тримає такий вид для кожного надісланого клієнту снапшота — це рівно той стан,
 * який клієнт матиме, якщо снапшот дійде. Клієнт тримає такі самі види для отриманих.
 * Коли клієнт підтверджує снапшот, обидві сторони мають однаковий вид — і він стає baseline
 * для наступного delta-снапшота.
 */
public final class WorldView {

    private final EntityTable[] tables = new EntityTable[EntityKind.values().length];

    public WorldView() {
        this(16);
    }

    public WorldView(int initialCapacity) {
        for (EntityKind kind : EntityKind.values()) {
            tables[kind.ordinal()] = new EntityTable(kind, initialCapacity);
        }
    }

    /** Порожній світ — baseline для снапшота з {@code baselineTick = 0}. */
    public static WorldView empty() {
        return new WorldView(4);
    }

    public EntityTable table(EntityKind kind) {
        return tables[kind.ordinal()];
    }

    public EntityTable enemies() {
        return table(EntityKind.ENEMY);
    }

    public EntityTable projectiles() {
        return table(EntityKind.PROJECTILE);
    }

    public EntityTable pickups() {
        return table(EntityKind.PICKUP);
    }

    public void clear() {
        for (EntityTable table : tables) {
            table.clear();
        }
    }

    /**
     * Будує вид зі стану симуляції. Списки мусять бути відсортовані за слотом —
     * {@code World.collectState} так і віддає.
     */
    public static WorldView of(SnapshotFormat format, List<EnemyState> enemies,
                               List<ProjectileState> projectiles, List<PickupState> pickups) {
        WorldView view = new WorldView(enemies.size());
        view.fill(format, enemies, projectiles, pickups);
        return view;
    }

    /** Те саме, що {@link #of}, але в уже наявні таблиці — щоб не виділяти пам'ять щоснапшота. */
    public void fill(SnapshotFormat format, List<EnemyState> enemyStates,
                     List<ProjectileState> projectileStates, List<PickupState> pickupStates) {
        clear();
        EntityTable enemyTable = enemies();
        for (EnemyState e : enemyStates) {
            int i = enemyTable.beginAdd(e.slot(), e.generation(), e.archetype());
            enemyTable.setValue(i, EntityKind.FIELD_X, EntityKind.ENEMY.toWire(EntityKind.FIELD_X, e.posX(), format));
            enemyTable.setValue(i, EntityKind.FIELD_Y, EntityKind.ENEMY.toWire(EntityKind.FIELD_Y, e.posY(), format));
            enemyTable.setValue(i, EntityKind.FIELD_HEADING,
                    EntityKind.ENEMY.toWire(EntityKind.FIELD_HEADING, e.heading(), format));
            enemyTable.setValue(i, EntityKind.FIELD_HEALTH,
                    EntityKind.ENEMY.toWire(EntityKind.FIELD_HEALTH, e.hpFraction(), format));
        }
        if (!format.projectileEvents()) {
            EntityTable projectileTable = projectiles();
            for (ProjectileState p : projectileStates) {
                int i = projectileTable.beginAdd(p.slot(), p.generation(), p.archetype());
                projectileTable.setValue(i, EntityKind.FIELD_X,
                        EntityKind.PROJECTILE.toWire(EntityKind.FIELD_X, p.posX(), format));
                projectileTable.setValue(i, EntityKind.FIELD_Y,
                        EntityKind.PROJECTILE.toWire(EntityKind.FIELD_Y, p.posY(), format));
                projectileTable.setValue(i, EntityKind.FIELD_HEADING,
                        EntityKind.PROJECTILE.toWire(EntityKind.FIELD_HEADING, p.heading(), format));
            }
        }
        EntityTable pickupTable = pickups();
        for (PickupState p : pickupStates) {
            int i = pickupTable.beginAdd(p.slot(), p.generation(), p.value());
            pickupTable.setValue(i, EntityKind.FIELD_X, EntityKind.PICKUP.toWire(EntityKind.FIELD_X, p.posX(), format));
            pickupTable.setValue(i, EntityKind.FIELD_Y, EntityKind.PICKUP.toWire(EntityKind.FIELD_Y, p.posY(), format));
        }
    }

    public List<EnemyState> enemyStates(SnapshotFormat format) {
        EntityTable t = enemies();
        EntityKind k = EntityKind.ENEMY;
        List<EnemyState> out = new ArrayList<>(t.size());
        for (int i = 0; i < t.size(); i++) {
            out.add(new EnemyState(t.slot(i), t.generation(i), t.tag(i),
                    k.fromWire(EntityKind.FIELD_X, t.value(i, EntityKind.FIELD_X), format),
                    k.fromWire(EntityKind.FIELD_Y, t.value(i, EntityKind.FIELD_Y), format),
                    k.fromWire(EntityKind.FIELD_HEADING, t.value(i, EntityKind.FIELD_HEADING), format),
                    k.fromWire(EntityKind.FIELD_HEALTH, t.value(i, EntityKind.FIELD_HEALTH), format)));
        }
        return out;
    }

    public List<ProjectileState> projectileStates(SnapshotFormat format) {
        EntityTable t = projectiles();
        EntityKind k = EntityKind.PROJECTILE;
        List<ProjectileState> out = new ArrayList<>(t.size());
        for (int i = 0; i < t.size(); i++) {
            out.add(new ProjectileState(t.slot(i), t.generation(i), t.tag(i),
                    k.fromWire(EntityKind.FIELD_X, t.value(i, EntityKind.FIELD_X), format),
                    k.fromWire(EntityKind.FIELD_Y, t.value(i, EntityKind.FIELD_Y), format),
                    k.fromWire(EntityKind.FIELD_HEADING, t.value(i, EntityKind.FIELD_HEADING), format)));
        }
        return out;
    }

    public List<PickupState> pickupStates(SnapshotFormat format) {
        EntityTable t = pickups();
        EntityKind k = EntityKind.PICKUP;
        List<PickupState> out = new ArrayList<>(t.size());
        for (int i = 0; i < t.size(); i++) {
            out.add(new PickupState(t.slot(i), t.generation(i), t.tag(i),
                    k.fromWire(EntityKind.FIELD_X, t.value(i, EntityKind.FIELD_X), format),
                    k.fromWire(EntityKind.FIELD_Y, t.value(i, EntityKind.FIELD_Y), format)));
        }
        return out;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof WorldView other && java.util.Arrays.equals(tables, other.tables);
    }

    @Override
    public int hashCode() {
        return java.util.Arrays.hashCode(tables);
    }

    @Override
    public String toString() {
        return "WorldView" + java.util.Arrays.toString(tables);
    }
}
