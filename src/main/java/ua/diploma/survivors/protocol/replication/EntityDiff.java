package ua.diploma.survivors.protocol.replication;

import java.util.Arrays;

/**
 * Що змінилось між baseline (те, що клієнт гарантовано має) і новим видом світу для однієї
 * таблиці сутностей. Кожен елемент — кандидат на запис у снапшоті:
 * <ul>
 *   <li>SPAWN — сутності немає в baseline (або в слоті вже інше покоління);</li>
 *   <li>UPDATE — є там і тут, але якісь поля відрізняються;</li>
 *   <li>DESPAWN — була в baseline, а тепер її немає (загинула або вийшла із зони інтересу).</li>
 * </ul>
 * Сутності, що не змінились, сюди не потрапляють взагалі — вони й дають економію delta-режиму.
 *
 * <p>Сервер обирає, які з кандидатів увійдуть у снапшот ({@link #select}): усі (режим full),
 * або скільки влізе в бюджет у порядку пріоритету. Невибрані лишаються у клієнта такими,
 * як у baseline, і будуть кандидатами знову в наступному снапшоті.
 *
 * <p>Елементи йдуть за зростанням слота — у тому ж порядку їх і треба писати на дріт.
 */
public final class EntityDiff {

    /** Скільки біт найбільше займає {@code indexDelta}: префікс 2 + 16. */
    public static final int MAX_INDEX_BITS = 18;

    private final EntityKind kind;
    private int size;
    private int[] slots = new int[64];
    private int[] ops = new int[64];
    private int[] targetIndex = new int[64];
    private int[] baselineIndex = new int[64];
    private int[] reasons = new int[64];
    private int[] masks = new int[64];
    private int[] costBits = new int[64];
    private boolean[] selected = new boolean[64];

    public EntityDiff(EntityKind kind) {
        this.kind = kind;
    }

    /**
     * Порівнює baseline з target одним проходом злиттям.
     *
     * @param world повний (не фільтрований interest-ом) вид світу: якщо сутність зникла з target,
     *              але досі є у світі — значить, вона вийшла із зони інтересу, а не загинула
     */
    public void compute(EntityTable baseline, EntityTable target, EntityTable world, SnapshotFormat format) {
        size = 0;
        int b = 0;
        int t = 0;
        while (b < baseline.size() || t < target.size()) {
            int bSlot = b < baseline.size() ? baseline.slot(b) : Integer.MAX_VALUE;
            int tSlot = t < target.size() ? target.slot(t) : Integer.MAX_VALUE;
            if (tSlot < bSlot) {
                add(tSlot, SnapshotCodec.OP_SPAWN, t, -1, 0, 0, spawnCost(format));
                t++;
            } else if (bSlot < tSlot) {
                int w = world.indexOf(bSlot);
                boolean stillExists = w >= 0 && world.generation(w) == baseline.generation(b);
                int reason = stillExists ? SnapshotCodec.DESPAWN_OUT_OF_INTEREST : SnapshotCodec.DESPAWN_REMOVED;
                add(bSlot, SnapshotCodec.OP_DESPAWN, -1, b, reason, 0, 2 + SnapshotCodec.DESPAWN_REASON_BITS);
                b++;
            } else {
                if (baseline.generation(b) != target.generation(t) || baseline.tag(b) != target.tag(t)) {
                    // Старий загинув, у слоті вже новий: клієнту досить SPAWN — він замінить запис.
                    // Тег (архетип) у UPDATE не передається, тож його зміна теж означає «нова сутність».
                    add(tSlot, SnapshotCodec.OP_SPAWN, t, b, 0, 0, spawnCost(format));
                } else if (!target.sameValues(t, baseline, b)) {
                    int mask = 0;
                    int cost = 2 + kind.fieldCount();
                    for (int f = 0; f < kind.fieldCount(); f++) {
                        int newValue = target.value(t, f);
                        int oldValue = baseline.value(b, f);
                        if (newValue != oldValue) {
                            mask |= 1 << f;
                            cost += SnapshotCodec.updatedFieldBits(kind, f, oldValue, newValue, format);
                        }
                    }
                    add(tSlot, SnapshotCodec.OP_UPDATE, t, b, 0, mask, cost);
                }
                b++;
                t++;
            }
        }
    }

    private int spawnCost(SnapshotFormat format) {
        int cost = 2 + EntityKind.GENERATION_BITS + EntityKind.TAG_BITS;
        for (int f = 0; f < kind.fieldCount(); f++) {
            cost += kind.fieldBits(f, format);
        }
        return cost;
    }

    private void add(int slot, int op, int target, int baseline, int reason, int mask, int cost) {
        if (size == slots.length) {
            int capacity = size * 2;
            slots = Arrays.copyOf(slots, capacity);
            ops = Arrays.copyOf(ops, capacity);
            targetIndex = Arrays.copyOf(targetIndex, capacity);
            baselineIndex = Arrays.copyOf(baselineIndex, capacity);
            reasons = Arrays.copyOf(reasons, capacity);
            masks = Arrays.copyOf(masks, capacity);
            costBits = Arrays.copyOf(costBits, capacity);
            selected = Arrays.copyOf(selected, capacity);
        }
        slots[size] = slot;
        ops[size] = op;
        targetIndex[size] = target;
        baselineIndex[size] = baseline;
        reasons[size] = reason;
        masks[size] = mask;
        costBits[size] = cost;
        selected[size] = false;
        size++;
    }

    public EntityKind kind() {
        return kind;
    }

    public int size() {
        return size;
    }

    public int slot(int i) {
        return slots[i];
    }

    public int op(int i) {
        return ops[i];
    }

    /** Індекс у target (для SPAWN/UPDATE) або −1. */
    public int targetIndex(int i) {
        return targetIndex[i];
    }

    /** Індекс у baseline (для UPDATE/DESPAWN і SPAWN поверх старого покоління) або −1. */
    public int baselineIndex(int i) {
        return baselineIndex[i];
    }

    public int reason(int i) {
        return reasons[i];
    }

    public int mask(int i) {
        return masks[i];
    }

    /** Розмір запису в бітах без {@code indexDelta} (той залежить від сусідів). */
    public int costBits(int i) {
        return costBits[i];
    }

    public boolean selected(int i) {
        return selected[i];
    }

    public void select(int i) {
        selected[i] = true;
    }

    public void selectAll() {
        Arrays.fill(selected, 0, size, true);
    }

    public int selectedCount() {
        int count = 0;
        for (int i = 0; i < size; i++) {
            if (selected[i]) {
                count++;
            }
        }
        return count;
    }
}
