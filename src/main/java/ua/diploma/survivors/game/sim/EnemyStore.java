package ua.diploma.survivors.game.sim;

/**
 * Усі вороги матчу у вигляді «структури масивів» (SoA, ADR-005).
 *
 * <p>Замість тисячі об'єктів {@code Enemy} — кілька масивів, де i-й елемент кожного належить
 * i-му ворогу. Плюси для нашого випадку:
 * <ul>
 *   <li>цикл «посунути всіх ворогів» іде по суцільних масивах float — процесору так значно легше,
 *       ніж стрибати по об'єктах, розкиданих по купі;</li>
 *   <li>пам'ять виділяється один раз при створенні матчу — під час гри GC не має чого збирати;</li>
 *   <li>індекс у масиві одразу є мережевим id (NETWORK_PROTOCOL.md §5.2).</li>
 * </ul>
 * Мінус — код менш «об'єктний», тож поля публічні і працювати з ними треба акуратно.
 */
public final class EnemyStore {

    public final float[] posX;
    public final float[] posY;
    public final float[] velX;
    public final float[] velY;
    public final float[] heading;
    public final float[] hp;
    /** HP при народженні: з хвилями вороги товстішають, тож тип сам по собі цього не визначає. */
    public final float[] maxHp;
    /** Відкидання від удару, м: додається до руху ворога в найближчому тіці й обнуляється. */
    public final float[] knockX;
    public final float[] knockY;
    public final byte[] archetype;
    public final boolean[] alive;
    private final SlotAllocator slots;

    public EnemyStore(int capacity, int reuseDelayTicks) {
        posX = new float[capacity];
        posY = new float[capacity];
        velX = new float[capacity];
        velY = new float[capacity];
        heading = new float[capacity];
        hp = new float[capacity];
        maxHp = new float[capacity];
        knockX = new float[capacity];
        knockY = new float[capacity];
        archetype = new byte[capacity];
        alive = new boolean[capacity];
        slots = new SlotAllocator(capacity, reuseDelayTicks);
    }

    /** @return слот нового ворога або −1, якщо місця немає */
    public int spawn(EnemyArchetype type, float x, float y, int tick) {
        return spawn(type, x, y, tick, 1f);
    }

    /** @param hpMultiplier у скільки разів ворог живучіший за базовий (росте з номером хвилі) */
    public int spawn(EnemyArchetype type, float x, float y, int tick, float hpMultiplier) {
        int i = slots.allocate(tick);
        if (i < 0) {
            return -1;
        }
        posX[i] = x;
        posY[i] = y;
        velX[i] = 0;
        velY[i] = 0;
        heading[i] = 0;
        knockX[i] = 0;
        knockY[i] = 0;
        hp[i] = type.baseHp * hpMultiplier;
        maxHp[i] = hp[i];
        archetype[i] = (byte) type.id;
        alive[i] = true;
        return i;
    }

    public void kill(int i, int tick) {
        alive[i] = false;
        slots.free(i, tick);
    }

    public EnemyArchetype type(int i) {
        return EnemyArchetype.byId(archetype[i]);
    }

    public int generation(int i) {
        return slots.generation(i);
    }

    /** Межа перебору: живі вороги лежать лише в [0, highWater). */
    public int highWater() {
        return slots.highWater();
    }

    public int count() {
        return slots.used();
    }

    public int capacity() {
        return slots.capacity();
    }
}
