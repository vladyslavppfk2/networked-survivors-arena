package ua.diploma.survivors.server.sim.combat;

import java.util.Arrays;
import ua.diploma.survivors.server.sim.enemy.EnemyStore;

/**
 * Де були вороги в кожному з останніх тіків — для lag compensation (GAME_SERVER.md §7).
 *
 * <p>Гравець бачить світ із запізненням: снапшот летить до нього половину RTT, а клієнт ще й
 * показує трохи минуле, щоб інтерполювати між снапшотами. Коли він стріляє лазером у ворога,
 * то цілиться туди, де ворог був на його екрані — тобто кілька тіків тому. Якщо перевіряти
 * влучання по поточних позиціях, рухомі цілі «втікають» з-під променя. Тому сервер тримає
 * коротку історію і перевіряє промінь саме по тому моменту, який бачив стрілець.
 *
 * <p>Пам'ять: кільце з {@code depth} копій позицій і поколінь, виділене один раз.
 * Записується в кінці кожного тіку — це рівно той стан, що йде в снапшот цього тіку.
 */
public final class PositionHistory {

    /** Покоління −1 означає «у цьому слоті тоді нікого не було». */
    public static final int EMPTY = -1;

    private final int depth;
    private final int[] ticks;
    private final int[] counts;
    private final float[][] posX;
    private final float[][] posY;
    private final int[][] generations;

    public PositionHistory(int depth, int capacity) {
        this.depth = depth;
        this.ticks = new int[depth];
        Arrays.fill(ticks, -1);
        this.counts = new int[depth];
        this.posX = new float[depth][capacity];
        this.posY = new float[depth][capacity];
        this.generations = new int[depth][capacity];
    }

    public void record(int tick, EnemyStore enemies) {
        int row = Math.floorMod(tick, depth);
        int count = enemies.highWater();
        ticks[row] = tick;
        counts[row] = count;
        System.arraycopy(enemies.posX, 0, posX[row], 0, count);
        System.arraycopy(enemies.posY, 0, posY[row], 0, count);
        int[] gen = generations[row];
        for (int i = 0; i < count; i++) {
            gen[i] = enemies.alive[i] ? enemies.generation(i) : EMPTY;
        }
    }

    public boolean has(int tick) {
        return tick >= 0 && ticks[Math.floorMod(tick, depth)] == tick;
    }

    public int count(int tick) {
        return counts[Math.floorMod(tick, depth)];
    }

    public float posX(int tick, int slot) {
        return posX[Math.floorMod(tick, depth)][slot];
    }

    public float posY(int tick, int slot) {
        return posY[Math.floorMod(tick, depth)][slot];
    }

    public int generation(int tick, int slot) {
        return generations[Math.floorMod(tick, depth)][slot];
    }
}
