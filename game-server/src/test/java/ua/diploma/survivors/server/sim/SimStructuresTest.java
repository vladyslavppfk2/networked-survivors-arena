package ua.diploma.survivors.server.sim;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SimStructuresTest {

    @Test
    void freedSlotIsReusedOnlyAfterDelayAndWithNewGeneration() {
        SlotAllocator slots = new SlotAllocator(4, 60);
        int a = slots.allocate(0);
        int b = slots.allocate(0);
        int generationBefore = slots.generation(a);

        slots.free(a, 10);
        assertThat(slots.allocate(20)).as("too early: a fresh slot is used instead").isEqualTo(2);
        assertThat(slots.allocate(70)).as("delay passed: freed slot comes back").isEqualTo(a);
        assertThat(slots.generation(a)).isEqualTo(generationBefore + 1);
        assertThat(b).isEqualTo(1);
    }

    @Test
    void allocatorReportsFullStore() {
        SlotAllocator slots = new SlotAllocator(2, 60);
        slots.allocate(0);
        slots.allocate(0);
        assertThat(slots.allocate(0)).isEqualTo(-1);
    }

    @Test
    void generationWrapsAroundInSixBits() {
        SlotAllocator slots = new SlotAllocator(1, 0);
        for (int i = 0; i < 64; i++) {
            slots.free(slots.allocate(i), i);
        }
        assertThat(slots.generation(0)).isZero();
    }

    /** Сітка мусить знаходити всіх, кого знайшов би повний перебір. Зайві кандидати — допустимі. */
    @Test
    void gridQueryFindsEverythingThatBruteForceFinds() {
        Random random = new Random(5);
        int n = 2_000;
        float[] xs = new float[n];
        float[] ys = new float[n];
        boolean[] alive = new boolean[n];
        for (int i = 0; i < n; i++) {
            xs[i] = random.nextFloat() * 100 - 50;
            ys[i] = random.nextFloat() * 100 - 50;
            alive[i] = random.nextInt(10) > 0;
        }
        SpatialGrid grid = new SpatialGrid(50, 1, n);
        grid.rebuild(n, xs, ys, alive);
        int[] out = new int[n];

        for (int q = 0; q < 200; q++) {
            float x = random.nextFloat() * 110 - 55; // інколи навіть за межею арени
            float y = random.nextFloat() * 110 - 55;
            float r = random.nextFloat() * 3;
            Set<Integer> found = new HashSet<>();
            int count = grid.query(x, y, r, out);
            for (int k = 0; k < count; k++) {
                found.add(out[k]);
                assertThat(alive[out[k]]).isTrue();
            }
            for (int i = 0; i < n; i++) {
                if (alive[i] && Math.hypot(xs[i] - x, ys[i] - y) <= r) {
                    assertThat(found).as("query %d misses item %d", q, i).contains(i);
                }
            }
        }
    }
}
