package ua.diploma.survivors.protocol.replication;

import java.util.Arrays;

/**
 * Кільце з останніх видів світу за тіками (§5.5). На сервері — надіслані клієнту снапшоти,
 * на клієнті — отримані. Baseline шукається тут за тіком.
 *
 * <p>32 записи при 15 снапшотах/с — це трохи більше двох секунд. Якщо клієнт не підтверджував
 * нічого довше, baseline «застарів»: сервер його вже забув і надсилає снапшот від порожнього
 * світу. Той самий проміжок закладено в затримку повторного використання слотів (2 с).
 */
public final class ViewRing {

    public static final int DEFAULT_CAPACITY = 32;

    private final WorldView[] views;
    private final int[] ticks;
    private int next;

    public ViewRing(int capacity) {
        views = new WorldView[capacity];
        ticks = new int[capacity];
        Arrays.fill(ticks, -1);
    }

    public void put(int tick, WorldView view) {
        views[next] = view;
        ticks[next] = tick;
        next = (next + 1) % views.length;
    }

    /** Вид для тіку або {@code null}, якщо такого немає (не надсилали / вже витіснено). */
    public WorldView get(int tick) {
        if (tick <= 0) {
            return null;
        }
        for (int i = 0; i < views.length; i++) {
            if (ticks[i] == tick) {
                return views[i];
            }
        }
        return null;
    }

    public void clear() {
        Arrays.fill(views, null);
        Arrays.fill(ticks, -1);
    }
}
