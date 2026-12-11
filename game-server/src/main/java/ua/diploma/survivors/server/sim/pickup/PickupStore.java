package ua.diploma.survivors.server.sim.pickup;

import ua.diploma.survivors.server.sim.SlotAllocator;

/**
 * Кристали досвіду на землі — ще одне SoA-сховище, як для ворогів і снарядів.
 * Кристали нерухомі й живуть хвилину: якщо їх ніхто не підібрав, вони зникають,
 * щоб арена не перетворилась на склад і снапшот не ріс безкінечно.
 */
public final class PickupStore {

    public final float[] posX;
    public final float[] posY;
    public final byte[] value;
    public final int[] expireTick;
    public final boolean[] alive;
    private final SlotAllocator slots;

    public PickupStore(int capacity, int reuseDelayTicks) {
        posX = new float[capacity];
        posY = new float[capacity];
        value = new byte[capacity];
        expireTick = new int[capacity];
        alive = new boolean[capacity];
        slots = new SlotAllocator(capacity, reuseDelayTicks);
    }

    /** @return слот або −1, якщо місця немає (тоді кристал просто не випадає) */
    public int spawn(float x, float y, int xp, int tick, int lifetimeTicks) {
        int i = slots.allocate(tick);
        if (i < 0) {
            return -1;
        }
        posX[i] = x;
        posY[i] = y;
        value[i] = (byte) Math.min(15, Math.max(1, xp));
        expireTick[i] = tick + lifetimeTicks;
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
