package ua.diploma.survivors.server.replication;

import java.util.Arrays;
import java.util.List;
import ua.diploma.survivors.protocol.bits.BitWriter;
import ua.diploma.survivors.protocol.message.GameEvent;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.replication.EntityDiff;
import ua.diploma.survivors.protocol.replication.EntityKind;
import ua.diploma.survivors.protocol.replication.EntityTable;
import ua.diploma.survivors.protocol.replication.SnapshotCodec;
import ua.diploma.survivors.protocol.replication.SnapshotFormat;
import ua.diploma.survivors.protocol.replication.ViewRing;
import ua.diploma.survivors.protocol.replication.WorldView;
import ua.diploma.survivors.server.config.ServerConfig;

/**
 * Збирає снапшоти для одного клієнта. Тут живуть усі техніки Phase 6, кожна під своїм прапорцем
 * конфігу, щоб експерименти могли вмикати їх по одній (PERFORMANCE.md §1):
 *
 * <ul>
 *   <li><b>delta compression</b> ({@code mode: delta}) — снапшот кодується відносно останнього
 *       підтвердженого клієнтом (baseline), тож незмінні сутності не передаються взагалі;</li>
 *   <li><b>interest management</b> ({@code interest: grid}) — клієнт отримує лише сутності поблизу
 *       свого гравця, з гістерезисом на межі;</li>
 *   <li><b>бюджет і пріоритети</b> ({@code budgetBytes}, {@code priority: accumulator}) — у delta-режимі
 *       снапшот не перевищує бюджету; що не влізло, чекає наступного разу, і в черзі першими
 *       стоять ті, хто чекає найдовше і ближче до гравця.</li>
 * </ul>
 * Квантизація і снаряди-події змінюють лише формат ({@link SnapshotFormat}) і тут
 * окремої логіки не потребують.
 *
 * <p>Один екземпляр на сесію; викликається лише з потоку матчу.
 */
public final class ClientReplicator {

    /** Радіус зони інтересу: видима область камери (~18 м по діагоналі) плюс запас. */
    public static final float INTEREST_RADIUS = 22f;
    /**
     * Виходить із зони сутність лише на більшій відстані. Без цього ворог, що топчеться
     * на межі, щоснапшота з'являвся б і зникав (а кожна поява — це повний SPAWN-запис).
     */
    public static final float INTEREST_EXIT_RADIUS = 26f;

    /** Поява й зникнення важливіші за будь-яке оновлення: клієнт без них бачить «привидів». */
    private static final float SPAWN_DESPAWN_PRIORITY = 1_000f;
    /** Відстань, на якій вага оновлення падає вдвічі. */
    private static final float PRIORITY_DISTANCE_HALF = 10f;

    private final ServerConfig.Replication config;
    private final SnapshotFormat format;
    private final boolean delta;
    private final boolean interest;
    private final boolean priority;
    private final ViewRing sent = new ViewRing(ViewRing.DEFAULT_CAPACITY);
    private final WorldView emptyView = WorldView.empty();
    /** Що клієнт матиме, якщо дійде останній снапшот, — від цього рахується гістерезис зони інтересу. */
    private WorldView lastSent = WorldView.empty();
    private final WorldView interestView = new WorldView(256);
    private final EntityDiff[] diffs = new EntityDiff[EntityKind.values().length];
    /** Накопичувачі пріоритету за слотами, окремо для кожного виду сутностей. */
    private final float[][] accumulated = new float[EntityKind.values().length][];
    private long[] order = new long[256];

    private int lastBaselineTick;
    private int lastDeferred;

    /**
     * @param capacities розміри сховищ ворогів, снарядів і кристалів — під накопичувачі пріоритету
     */
    public ClientReplicator(ServerConfig.Replication config, int enemyCapacity, int projectileCapacity,
                            int pickupCapacity) {
        this.config = config;
        this.format = formatOf(config);
        this.delta = config.mode() == ServerConfig.ReplicationMode.DELTA;
        this.interest = config.interest() == ServerConfig.InterestMode.GRID;
        this.priority = delta && config.priority() == ServerConfig.PriorityMode.ACCUMULATOR;
        for (EntityKind kind : EntityKind.values()) {
            diffs[kind.ordinal()] = new EntityDiff(kind);
        }
        accumulated[EntityKind.ENEMY.ordinal()] = new float[enemyCapacity];
        accumulated[EntityKind.PROJECTILE.ordinal()] = new float[projectileCapacity];
        accumulated[EntityKind.PICKUP.ordinal()] = new float[pickupCapacity];
    }

    public static SnapshotFormat formatOf(ServerConfig.Replication config) {
        return SnapshotFormat.fromFlags(config.flags());
    }

    /**
     * Пише снапшот для клієнта.
     *
     * @param world      повний вид світу цього тіку (один на всіх клієнтів)
     * @param ackedTick  останній снапшот, який клієнт підтвердив ({@code lastSnapshotTick} з INPUT)
     * @return вид, який матиме клієнт після цього снапшота (вже збережений як можливий baseline)
     */
    public WorldView write(BitWriter w, int serverTick, int lastProcessedInput, int ackedTick, WorldView world,
                           List<PlayerState> players, int clientIndex, List<GameEvent> events, int eventFrom) {
        // 1. Від чого кодуємо. У режимі full — завжди від порожнього світу, тобто «весь світ».
        WorldView baseline = delta ? sent.get(ackedTick) : null;
        int baselineTick = baseline == null ? 0 : ackedTick;
        if (baseline == null) {
            baseline = emptyView;
        }
        lastBaselineTick = baselineTick;

        // 2. Що клієнт мав би бачити зараз.
        PlayerState me = find(players, clientIndex);
        WorldView target = world;
        if (interest && me != null) {
            filterByInterest(world, me.posX(), me.posY());
            target = interestView;
        }

        // 3. Обов'язкова частина: заголовок, гравці, події.
        SnapshotCodec.writeHeader(w, serverTick, baselineTick, lastProcessedInput, eventFrom);
        SnapshotCodec.writePlayers(w, format, players, clientIndex);
        SnapshotCodec.writeEvents(w, events);

        // 4. Кандидати і вибір того, що влізе.
        List<EntityKind> sections = SnapshotCodec.sections(format);
        int candidates = 0;
        for (EntityKind kind : sections) {
            EntityDiff diff = diffs[kind.ordinal()];
            diff.compute(baseline.table(kind), target.table(kind), world.table(kind), format);
            candidates += diff.size();
        }
        if (delta) {
            int budgetBits = config.budgetBytes() * 8 - w.bitsWritten() - sections.size() * SnapshotCodec.SECTION_COUNT_BITS;
            selectWithinBudget(sections, candidates, budgetBits, baseline, target, me);
        } else {
            for (EntityKind kind : sections) {
                diffs[kind.ordinal()].selectAll();
            }
        }

        // 5. Запис і новий вид клієнта.
        WorldView result = new WorldView(target.enemies().size() + 16);
        int deferred = 0;
        for (EntityKind kind : sections) {
            EntityDiff diff = diffs[kind.ordinal()];
            SnapshotCodec.writeSection(w, format, baseline.table(kind), target.table(kind), diff, result.table(kind));
            deferred += diff.size() - diff.selectedCount();
        }
        lastDeferred = deferred;
        sent.put(serverTick, result);
        lastSent = result;
        return result;
    }

    /**
     * Жадібний вибір у межах бюджету. З пріоритетами — за спаданням накопиченого пріоритету;
     * без них — просто за порядком слотів (наївний варіант для порівняння: далекі слоти
     * систематично «голодують»).
     */
    private void selectWithinBudget(List<EntityKind> sections, int candidates, int budgetBits,
                                    WorldView baseline, WorldView target, PlayerState me) {
        if (order.length < candidates) {
            order = new long[Math.max(candidates, order.length * 2)];
        }
        int n = 0;
        for (EntityKind kind : sections) {
            EntityDiff diff = diffs[kind.ordinal()];
            float[] acc = accumulated[kind.ordinal()];
            for (int i = 0; i < diff.size(); i++) {
                int id = (kind.ordinal() << 24) | i;
                if (priority) {
                    int slot = diff.slot(i);
                    acc[slot] += weight(kind, diff, i, baseline, target, me);
                    // Для невід'ємних float порядок їхніх бітів збігається з порядком чисел,
                    // тож пріоритет і номер кандидата пакуємо в один long і сортуємо примітивами.
                    order[n++] = ((long) Float.floatToIntBits(acc[slot]) << 32) | id;
                } else {
                    order[n++] = id;
                }
            }
        }
        if (priority) {
            Arrays.sort(order, 0, n);
        }
        int left = budgetBits;
        for (int k = 0; k < n; k++) {
            long entry = priority ? order[n - 1 - k] : order[k];
            int id = (int) entry;
            EntityKind kind = EntityKind.values()[id >>> 24];
            EntityDiff diff = diffs[kind.ordinal()];
            int i = id & 0xFFFFFF;
            int cost = diff.costBits(i) + EntityDiff.MAX_INDEX_BITS;
            if (cost <= left) {
                diff.select(i);
                left -= cost;
                if (priority) {
                    accumulated[kind.ordinal()][diff.slot(i)] = 0f;
                }
            }
        }
    }

    /**
     * Наскільки терміново клієнту треба дізнатися про цю зміну. Ближчі до гравця сутності
     * важливіші (з ними він взаємодіє), снаряди — важливіші за ворогів (летять швидко,
     * застаріла позиція помітна одразу), кристали — найменш важливі.
     */
    private float weight(EntityKind kind, EntityDiff diff, int i, WorldView baseline, WorldView target, PlayerState me) {
        if (diff.op(i) != SnapshotCodec.OP_UPDATE) {
            return SPAWN_DESPAWN_PRIORITY;
        }
        float base = switch (kind) {
            case ENEMY -> 1f;
            case PROJECTILE -> 2f;
            case PICKUP -> 0.5f;
        };
        if (me == null) {
            return base;
        }
        EntityTable table = target.table(kind);
        int t = diff.targetIndex(i);
        float x = kind.fromWire(EntityKind.FIELD_X, table.value(t, EntityKind.FIELD_X), format);
        float y = kind.fromWire(EntityKind.FIELD_Y, table.value(t, EntityKind.FIELD_Y), format);
        float distance = (float) Math.hypot(x - me.posX(), y - me.posY());
        return base / (1f + distance / PRIORITY_DISTANCE_HALF);
    }

    /**
     * Зона інтересу з гістерезисом: сутність входить у вид клієнта ближче за
     * {@link #INTEREST_RADIUS}, а виходить — лише далі за {@link #INTEREST_EXIT_RADIUS}.
     */
    private void filterByInterest(WorldView world, float centerX, float centerY) {
        float enter2 = INTEREST_RADIUS * INTEREST_RADIUS;
        float exit2 = INTEREST_EXIT_RADIUS * INTEREST_EXIT_RADIUS;
        for (EntityKind kind : EntityKind.values()) {
            EntityTable source = world.table(kind);
            EntityTable out = interestView.table(kind);
            EntityTable known = lastSent.table(kind);
            out.clear();
            for (int i = 0; i < source.size(); i++) {
                float dx = kind.fromWire(EntityKind.FIELD_X, source.value(i, EntityKind.FIELD_X), format) - centerX;
                float dy = kind.fromWire(EntityKind.FIELD_Y, source.value(i, EntityKind.FIELD_Y), format) - centerY;
                float d2 = dx * dx + dy * dy;
                boolean include = d2 <= enter2;
                if (!include && d2 <= exit2) {
                    int k = known.indexOf(source.slot(i));
                    include = k >= 0 && known.generation(k) == source.generation(i);
                }
                if (include) {
                    out.addFrom(source, i);
                }
            }
        }
    }

    private static PlayerState find(List<PlayerState> players, int clientIndex) {
        for (PlayerState p : players) {
            if (p.clientIndex() == clientIndex) {
                return p;
            }
        }
        return null;
    }

    public SnapshotFormat format() {
        return format;
    }

    /** Від якого тіку закодовано останній снапшот (0 — від порожнього світу). */
    public int lastBaselineTick() {
        return lastBaselineTick;
    }

    /** Скільки змін не влізло в бюджет останнього снапшота і чекає наступного. */
    public int lastDeferred() {
        return lastDeferred;
    }
}
