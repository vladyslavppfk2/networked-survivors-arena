package ua.diploma.survivors.game.sim;

/**
 * Снаряди матчу, так само як вороги, — у вигляді масивів (див. {@code EnemyStore}).
 * Снаряди живуть секунду-дві і створюються десятками на секунду, тож уникнути алокацій
 * на кожен постріл тут особливо доречно.
 */
public final class ProjectileStore {

    /** Найбільше пробивання серед усієї зброї на максимальному рівні. */
    static final int MAX_PIERCE = 8;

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
    /** Скількох ворогів снаряд ще може зачепити. */
    public final int[] hitsLeft;
    /**
     * Кого він уже зачепив (перші {@link #hitCount}): крізь ворога снаряд летить кілька тіків
     * поспіль і без цього списку бив би його щотіку. Досить номера слота — слот загиблого
     * не віддадуть новому ворогу, доки снаряд летить (затримка повторного використання довша за політ).
     */
    private final int[][] hitEnemies;
    private final int[] hitCount;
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
        hitsLeft = new int[capacity];
        hitEnemies = new int[capacity][MAX_PIERCE];
        hitCount = new int[capacity];
        slots = new SlotAllocator(capacity, reuseDelayTicks);
    }

    /** @return слот снаряда або −1, якщо ліміт вичерпано (тоді постріл просто не відбувається) */
    public int spawn(Weapon weapon, int level, float damageValue, int ownerIndex, float x, float y, float angle,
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
        hitsLeft[i] = weapon.pierce(level);
        hitCount[i] = 0;
        alive[i] = true;
        return i;
    }

    /** Запам'ятовує влучання. @return чи снаряд летить далі */
    public boolean hit(int i, int enemy) {
        hitEnemies[i][hitCount[i]++] = enemy;
        return --hitsLeft[i] > 0;
    }

    public boolean alreadyHit(int i, int enemy) {
        for (int k = 0; k < hitCount[i]; k++) {
            if (hitEnemies[i][k] == enemy) {
                return true;
            }
        }
        return false;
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
