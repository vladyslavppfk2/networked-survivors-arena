package ua.diploma.survivors.protocol.replication;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.message.GameEvent;
import ua.diploma.survivors.protocol.message.InputCommand;
import ua.diploma.survivors.protocol.message.SnapshotMessage;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.packet.BitReader;
import ua.diploma.survivors.protocol.packet.BitWriter;
import ua.diploma.survivors.protocol.packet.IndexDelta;

/**
 * Кодування снапшота на дріт і назад (NETWORK_PROTOCOL.md §5). Один формат на всі режими:
 * {@code full} — це просто снапшот від порожнього baseline, де вибрано всі сутності.
 *
 * <pre>
 * заголовок: serverTick 32 | baselineTick 32 | lastProcessedInput 32 | eventFrom 16
 * гравці:    count 3 × { clientIndex 2, exact 1, entityId 16, pos ×2, vel ×2, aim 12, hp 10, maxHp 10,
 *                        state 3, level 6, xp 16, xpToNext 16 }
 * події:     count 8 × GameEvent
 * вороги:    count 16 × запис
 * снаряди:   count 16 × запис          (немає, якщо снаряди йдуть подіями)
 * кристали:  count 16 × запис
 *
 * запис:     indexDelta | op 2 | SPAWN:   generation 6, tag 4, усі поля
 *                              | UPDATE:  маска полів, змінені поля
 *                              | DESPAWN: причина 2
 * </pre>
 *
 * <p>Події стоять перед сутностями навмисно: сервер спершу пише все обов'язкове (заголовок,
 * гравців, події), міряє, скільки біт лишилось до бюджету, і лише тоді вирішує, які сутності
 * встигнуть у цей снапшот.
 *
 * <p>Гравців завжди не більше чотирьох, і клієнту потрібні всі, тож вони пишуться цілком
 * у кожному снапшоті, без delta. Позицію і швидкість <i>власного</i> гравця (прапорець
 * {@code exact}) сервер не квантує ніколи: на них клієнт робить reconciliation, і навіть
 * сантиметрова розбіжність там дає помітне «смикання».
 */
public final class SnapshotCodec {

    public static final int OP_UPDATE = 0b00;
    public static final int OP_SPAWN = 0b01;
    public static final int OP_DESPAWN = 0b10;
    /** Синонім SPAWN із часів, коли був лише режим full. Читаємо так само, як SPAWN. */
    public static final int OP_FULL = 0b11;

    public static final int DESPAWN_REASON_BITS = 2;
    /** Сутність зникла зі світу: ворог загинув, снаряд влучив або згас, кристал підібрали. */
    public static final int DESPAWN_REMOVED = 0;
    /** Сутність досі є, але вийшла із зони інтересу цього клієнта. */
    public static final int DESPAWN_OUT_OF_INTEREST = 1;

    public static final int HEADER_BITS = 32 + 32 + 32 + 16;
    public static final int SECTION_COUNT_BITS = 16;
    public static final int MAX_EVENTS = 255;

    /** Мала зміна координати: 7 біт зі знаком, тобто до ±1 м при кроці 1/64 м. */
    static final int SMALL_DELTA_BITS = 7;
    private static final int SMALL_DELTA_MIN = -(1 << (SMALL_DELTA_BITS - 1));
    private static final int SMALL_DELTA_MAX = (1 << (SMALL_DELTA_BITS - 1)) - 1;

    private static final WorldView EMPTY = WorldView.empty();

    private SnapshotCodec() {
    }

    /** Розібраний снапшот: дані для гри і вид світу, який треба зберегти як можливий baseline. */
    public record Decoded(SnapshotMessage message, WorldView view) {
    }

    /** Види сутностей у тому порядку, в якому їхні секції йдуть на дроті. */
    public static List<EntityKind> sections(SnapshotFormat format) {
        return format.projectileEvents()
                ? List.of(EntityKind.ENEMY, EntityKind.PICKUP)
                : List.of(EntityKind.ENEMY, EntityKind.PROJECTILE, EntityKind.PICKUP);
    }

    // ------------------------------------------------------------------------------------
    // Запис
    // ------------------------------------------------------------------------------------

    public static void writeHeader(BitWriter w, int serverTick, int baselineTick, int lastProcessedInput, int eventFrom) {
        w.writeBits(serverTick, 32);
        w.writeBits(baselineTick, 32);
        w.writeBits(lastProcessedInput, 32);
        w.writeUnsigned(eventFrom, 16);
    }

    /**
     * @param exactClientIndex чий стан писати без квантизації (власний гравець отримувача), або −1
     */
    public static void writePlayers(BitWriter w, SnapshotFormat format, List<PlayerState> players, int exactClientIndex) {
        if (players.size() > SnapshotMessage.MAX_PLAYERS) {
            throw new IllegalArgumentException("too many players");
        }
        w.writeUnsigned(players.size(), 3);
        for (PlayerState p : players) {
            boolean exact = !format.quantized() || p.clientIndex() == exactClientIndex;
            w.writeUnsigned(p.clientIndex(), 2);
            w.writeBool(exact);
            w.writeUnsigned(p.entityId(), 16);
            if (exact) {
                w.writeFloat(p.posX());
                w.writeFloat(p.posY());
                w.writeFloat(p.velX());
                w.writeFloat(p.velY());
            } else {
                w.writeUnsigned(Quantization.quantizePosition(p.posX()), Quantization.POSITION_BITS);
                w.writeUnsigned(Quantization.quantizePosition(p.posY()), Quantization.POSITION_BITS);
                w.writeUnsigned(Quantization.quantizeVelocity(p.velX()), Quantization.VELOCITY_BITS);
                w.writeUnsigned(Quantization.quantizeVelocity(p.velY()), Quantization.VELOCITY_BITS);
            }
            w.writeUnsigned(p.aimAngle(), InputCommand.AIM_BITS);
            w.writeUnsigned(p.hp(), 10);
            w.writeUnsigned(p.maxHp(), 10);
            w.writeUnsigned(p.state(), 3);
            w.writeUnsigned(p.level(), 6);
            w.writeUnsigned(p.xp(), 16);
            w.writeUnsigned(p.xpToNext(), 16);
        }
    }

    public static void writeEvents(BitWriter w, List<GameEvent> events) {
        if (events.size() > MAX_EVENTS) {
            throw new IllegalArgumentException("too many events");
        }
        w.writeUnsigned(events.size(), 8);
        for (GameEvent event : events) {
            event.write(w);
        }
    }

    /**
     * Пише вибрані записи {@code diff} і одночасно будує {@code result} — вид, який матиме клієнт
     * після цього снапшота: baseline, до якого застосовано рівно ці записи. Невибрані зміни
     * у {@code result} не потрапляють — клієнт про них ще не знає.
     *
     * <p>Клієнт у {@link #readSection} робить те саме злиття з того самого baseline, тож обидві
     * сторони отримують однакову таблицю. Це головний інваріант delta compression, і його
     * перевіряє property-тест.
     */
    public static void writeSection(BitWriter w, SnapshotFormat format, EntityTable baseline, EntityTable target,
                                    EntityDiff diff, EntityTable result) {
        EntityKind kind = diff.kind();
        result.clear();
        w.writeUnsigned(diff.selectedCount(), SECTION_COUNT_BITS);
        int b = 0;
        int previous = IndexDelta.START;
        for (int i = 0; i < diff.size(); i++) {
            int slot = diff.slot(i);
            while (b < baseline.size() && baseline.slot(b) < slot) {
                result.addFrom(baseline, b++);
            }
            boolean inBaseline = b < baseline.size() && baseline.slot(b) == slot;
            if (!diff.selected(i)) {
                if (inBaseline) {
                    result.addFrom(baseline, b++);
                }
                continue;
            }
            IndexDelta.write(w, previous, slot);
            previous = slot;
            int op = diff.op(i);
            w.writeUnsigned(op, 2);
            int t = diff.targetIndex(i);
            switch (op) {
                case OP_SPAWN -> {
                    w.writeUnsigned(target.generation(t), EntityKind.GENERATION_BITS);
                    w.writeUnsigned(target.tag(t), EntityKind.TAG_BITS);
                    for (int f = 0; f < kind.fieldCount(); f++) {
                        w.writeBits(target.value(t, f), kind.fieldBits(f, format));
                    }
                    result.addFrom(target, t);
                }
                case OP_UPDATE -> {
                    int mask = diff.mask(i);
                    w.writeBits(mask, kind.fieldCount());
                    for (int f = 0; f < kind.fieldCount(); f++) {
                        if ((mask & (1 << f)) != 0) {
                            writeUpdatedField(w, kind, f, baseline.value(b, f), target.value(t, f), format);
                        }
                    }
                    result.addFrom(target, t);
                }
                case OP_DESPAWN -> w.writeUnsigned(diff.reason(i), DESPAWN_REASON_BITS);
                default -> throw new IllegalStateException("unexpected op " + op);
            }
            if (inBaseline) {
                b++;
            }
        }
        while (b < baseline.size()) {
            result.addFrom(baseline, b++);
        }
    }

    /** Скільки біт займе змінене поле в записі UPDATE — для підрахунку бюджету. */
    static int updatedFieldBits(EntityKind kind, int field, int oldValue, int newValue, SnapshotFormat format) {
        if (format.quantized() && kind.isPosition(field)) {
            int delta = newValue - oldValue;
            return 1 + (delta >= SMALL_DELTA_MIN && delta <= SMALL_DELTA_MAX ? SMALL_DELTA_BITS : Quantization.POSITION_BITS);
        }
        return kind.fieldBits(field, format);
    }

    /**
     * Координати квантованого ворога між снапшотами зазвичай змінюються на кілька кроків:
     * ворог іде 2–5 м/с, тобто 0,2–0,4 м за снапшот. Тому пишемо різницю з baseline у 7 бітах
     * (прапорець «мала» + знакове число), а повне значення — лише для великих стрибків.
     */
    private static void writeUpdatedField(BitWriter w, EntityKind kind, int field, int oldValue, int newValue,
                                          SnapshotFormat format) {
        if (format.quantized() && kind.isPosition(field)) {
            int delta = newValue - oldValue;
            boolean small = delta >= SMALL_DELTA_MIN && delta <= SMALL_DELTA_MAX;
            w.writeBool(small);
            if (small) {
                w.writeSigned(delta, SMALL_DELTA_BITS);
            } else {
                w.writeUnsigned(newValue, Quantization.POSITION_BITS);
            }
            return;
        }
        w.writeBits(newValue, kind.fieldBits(field, format));
    }

    /**
     * Увесь світ одним снапшотом від порожнього baseline — те, що робить режим {@code full}.
     * Зручно і для тестів: можна закодувати готовий {@link SnapshotMessage}.
     */
    public static void writeComplete(BitWriter w, SnapshotFormat format, SnapshotMessage snapshot, int exactClientIndex) {
        if (snapshot.baselineTick() != 0) {
            throw new IllegalArgumentException("complete snapshot must have baselineTick 0");
        }
        writeHeader(w, snapshot.serverTick(), 0, snapshot.lastProcessedInput(), snapshot.eventFrom());
        writePlayers(w, format, snapshot.players(), exactClientIndex);
        writeEvents(w, snapshot.events());
        WorldView world = WorldView.of(format, snapshot.enemies(), snapshot.projectiles(), snapshot.pickups());
        for (EntityKind kind : sections(format)) {
            EntityDiff diff = new EntityDiff(kind);
            diff.compute(EMPTY.table(kind), world.table(kind), world.table(kind), format);
            diff.selectAll();
            writeSection(w, format, EMPTY.table(kind), world.table(kind), diff, new EntityTable(kind, diff.size()));
        }
    }

    // ------------------------------------------------------------------------------------
    // Читання
    // ------------------------------------------------------------------------------------

    /**
     * Розбирає снапшот.
     *
     * @param baselines за тіком знаходить вид світу з раніше отриманого снапшота
     * @return {@code null}, якщо снапшот закодовано від baseline, якого в нас немає. Такий снапшот
     *         просто ігноруємо: ми не підтверджуємо новіший тік, сервер це побачить і рано чи пізно
     *         закодує від того, що в нас є (або від порожнього світу)
     */
    public static Decoded read(BitReader r, SnapshotFormat format, IntFunction<WorldView> baselines) {
        int serverTick = r.readBits(32);
        int baselineTick = r.readBits(32);
        int lastProcessedInput = r.readBits(32);
        int eventFrom = r.readBits(16);
        WorldView baseline = baselineTick == 0 ? EMPTY : baselines.apply(baselineTick);
        if (baseline == null) {
            return null;
        }
        List<PlayerState> players = readPlayers(r);
        List<GameEvent> events = readEvents(r);
        WorldView view = new WorldView(baseline.enemies().size() + 16);
        for (EntityKind kind : sections(format)) {
            readSection(r, format, baseline.table(kind), view.table(kind));
        }
        SnapshotMessage message = new SnapshotMessage(serverTick, baselineTick, lastProcessedInput, eventFrom, players,
                view.enemyStates(format), view.projectileStates(format), view.pickupStates(format), events);
        return new Decoded(message, view);
    }

    /** Снапшот, який не посилається на baseline (режим full, тести). */
    public static SnapshotMessage readComplete(BitReader r, SnapshotFormat format) {
        Decoded decoded = read(r, format, tick -> null);
        if (decoded == null) {
            throw new ProtocolException("snapshot refers to a baseline, but none is available");
        }
        return decoded.message();
    }

    private static List<PlayerState> readPlayers(BitReader r) {
        int count = r.readBits(3);
        if (count > SnapshotMessage.MAX_PLAYERS) {
            throw new ProtocolException("bad player count " + count);
        }
        List<PlayerState> players = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int clientIndex = r.readBits(2);
            boolean exact = r.readBool();
            int entityId = r.readBits(16);
            float posX;
            float posY;
            float velX;
            float velY;
            if (exact) {
                posX = r.readFloat();
                posY = r.readFloat();
                velX = r.readFloat();
                velY = r.readFloat();
            } else {
                posX = Quantization.dequantizePosition(r.readBits(Quantization.POSITION_BITS));
                posY = Quantization.dequantizePosition(r.readBits(Quantization.POSITION_BITS));
                velX = Quantization.dequantizeVelocity(r.readBits(Quantization.VELOCITY_BITS));
                velY = Quantization.dequantizeVelocity(r.readBits(Quantization.VELOCITY_BITS));
            }
            players.add(new PlayerState(clientIndex, entityId, posX, posY, velX, velY,
                    r.readBits(InputCommand.AIM_BITS), r.readBits(10), r.readBits(10), r.readBits(3),
                    r.readBits(6), r.readBits(16), r.readBits(16)));
        }
        return players;
    }

    private static List<GameEvent> readEvents(BitReader r) {
        int count = r.readBits(8);
        List<GameEvent> events = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            events.add(GameEvent.read(r));
        }
        return events;
    }

    /** Застосовує записи секції до baseline — дзеркало {@link #writeSection}. */
    static void readSection(BitReader r, SnapshotFormat format, EntityTable baseline, EntityTable result) {
        EntityKind kind = baseline.kind();
        result.clear();
        int count = r.readBits(SECTION_COUNT_BITS);
        int b = 0;
        int previous = IndexDelta.START;
        for (int k = 0; k < count; k++) {
            int slot = IndexDelta.read(r, previous);
            previous = slot;
            while (b < baseline.size() && baseline.slot(b) < slot) {
                result.addFrom(baseline, b++);
            }
            boolean inBaseline = b < baseline.size() && baseline.slot(b) == slot;
            int op = r.readBits(2);
            switch (op) {
                case OP_SPAWN, OP_FULL -> {
                    int index = result.beginAdd(slot, r.readBits(EntityKind.GENERATION_BITS), r.readBits(EntityKind.TAG_BITS));
                    for (int f = 0; f < kind.fieldCount(); f++) {
                        result.setValue(index, f, r.readBits(kind.fieldBits(f, format)));
                    }
                }
                case OP_UPDATE -> {
                    if (!inBaseline) {
                        throw new ProtocolException("UPDATE for " + kind + " slot " + slot + " missing in baseline");
                    }
                    int mask = r.readBits(kind.fieldCount());
                    int index = result.beginAdd(slot, baseline.generation(b), baseline.tag(b));
                    for (int f = 0; f < kind.fieldCount(); f++) {
                        int old = baseline.value(b, f);
                        result.setValue(index, f, (mask & (1 << f)) != 0 ? readUpdatedField(r, kind, f, old, format) : old);
                    }
                }
                default -> {
                    if (!inBaseline) {
                        throw new ProtocolException("DESPAWN for " + kind + " slot " + slot + " missing in baseline");
                    }
                    r.readBits(DESPAWN_REASON_BITS); // причина потрібна лише для візуалу (смерть чи «зник з поля зору»)
                }
            }
            if (inBaseline) {
                b++;
            }
        }
        while (b < baseline.size()) {
            result.addFrom(baseline, b++);
        }
    }

    private static int readUpdatedField(BitReader r, EntityKind kind, int field, int oldValue, SnapshotFormat format) {
        if (format.quantized() && kind.isPosition(field)) {
            return r.readBool() ? oldValue + r.readSigned(SMALL_DELTA_BITS) : r.readBits(Quantization.POSITION_BITS);
        }
        return r.readBits(kind.fieldBits(field, format));
    }
}
