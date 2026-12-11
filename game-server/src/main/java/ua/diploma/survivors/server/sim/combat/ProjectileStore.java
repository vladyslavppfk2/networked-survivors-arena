package ua.diploma.survivors.server.sim.combat;

import ua.diploma.survivors.server.sim.SlotAllocator;

/**
 * Снаряди матчу, так само як вороги, — у вигляді масивів (див. {@code EnemyStore}).
 * Снаряди живуть секунду-дві і створюються десятками на секунду, тож уникнути алокацій
 * на кожен постріл тут особливо доречно.
 */
public final class ProjectileStore {

    public final float[] posX;
    public final float[] posY;
    /** Одиничний вектор напрямку. */
    public final float[] dirX;
    public final float[] dirY;
    public final float[] heading;
    public final int[] expireTick;
    /** Шкода фіксується в момент пострілу: апгрейд, узятий пізніше, на кулі в польоті не впливає. */
    public final float[] damage;
    public final byte[] owner;
    public final byte[] archetype;
    public final boolean[] alive;
    private final SlotAllocator slots;

    public ProjectileStore(int capacity, int reuseDelayTicks) {
        posX = new float[capacity];
        posY = new float[capacity];
        dirX = new float[capacity];
        dirY = new float[capacity];
        heading = new float[capacity];
        expireTick = new int[capacity];
        damage = new float[capacity];
        owner = new byte[capacity];
        archetype = new byte[capacity];
        alive = new boolean[capacity];
        slots = new SlotAllocator(capacity, reuseDelayTicks);
    }

    /** @return слот снаряда або −1, якщо ліміт вичерпано (тоді постріл просто не відбувається) */
    public int spawn(Weapon weapon, float damageValue, int ownerIndex, float x, float y, float angle,
                     int tick, int tickRate) {
        int i = slots.allocate(tick);
        if (i < 0) {
            return -1;
        }
        posX[i] = x;
        posY[i] = y;
        dirX[i] = (float) Math.cos(angle);
        dirY[i] = (float) Math.sin(angle);
        heading[i] = angle;
        expireTick[i] = tick + Math.max(1, Math.round(weapon.reach / weapon.projectileSpeed * tickRate));
        damage[i] = damageValue;
        owner[i] = (byte) ownerIndex;
        archetype[i] = (byte) weapon.projectileArchetype;
        alive[i] = true;
        return i;
    }

    public void remove(int i, int tick) {
        alive[i] = false;
        slots.free(i, tick);
    }

    public int generation(int i) {
        return slots.generation(i);
    }

    public int highWater() {
        return slots.highWater();
    }

    public int count() {
        return slots.used();
    }
}
