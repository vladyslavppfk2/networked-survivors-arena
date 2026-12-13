package ua.diploma.survivors.game.sim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class GameMapTest {

    private static final float R = PlayerEntity.RADIUS;

    /** Карта 40×40 із прямокутниками стін {x, y, ширина, висота} — координати світові. */
    static GameMap map(int[]... walls) {
        return GameMap.parse("test", rows(walls));
    }

    static List<String> rows(int[]... walls) {
        char[][] cells = new char[40][40];
        for (char[] row : cells) {
            Arrays.fill(row, '.');
        }
        for (int[] w : walls) {
            for (int x = w[0]; x < w[0] + w[2]; x++) {
                for (int y = w[1]; y < w[1] + w[3]; y++) {
                    cells[19 - y][x + 20] = '#';
                }
            }
        }
        List<String> rows = new ArrayList<>();
        for (char[] row : cells) {
            rows.add(new String(row));
        }
        return rows;
    }

    @Test
    void wallStopsAndLetsSlide() {
        GameMap map = map(new int[]{6, -5, 2, 10});
        float[] p = new float[2];

        map.move(5, 0, 5.9f, 0.5f, R, p);

        assertThat(p[0]).isCloseTo(6 - R, within(1e-3f));
        assertThat(p[1]).as("movement along the wall is not lost").isCloseTo(0.5f, within(1e-3f));
    }

    @Test
    void fastKnockbackDoesNotJumpThroughWall() {
        GameMap map = map(new int[]{6, -5, 2, 10});
        float[] p = new float[2];

        map.move(5.5f, 0, 9.5f, 0, 0.25f, p);

        assertThat(p[0]).isLessThan(6);
    }

    @Test
    void wanderingBodyNeverEndsUpInsideWall() {
        GameMap dungeon = GameMap.load("dungeon");
        SplittableRandom random = new SplittableRandom(3);
        float[] p = new float[2];
        for (float radius : new float[]{0.25f, R, EnemyArchetype.MAX_RADIUS}) {
            float x = 0;
            float y = 0;
            for (int i = 0; i < 50_000; i++) {
                double angle = i / 40 * 2.4;
                float length = random.nextInt(20) == 0 ? 1.7f : 0.2f;
                dungeon.move(x, y, x + (float) Math.cos(angle) * length, y + (float) Math.sin(angle) * length, radius, p);
                x = p[0];
                y = p[1];
                assertThat(dungeon.fits(x, y, radius - 0.01f)).as("r=%s step %d at %s;%s", radius, i, x, y).isTrue();
            }
        }
    }

    @Test
    void raycastStopsAtFirstWall() {
        GameMap map = map(new int[]{6, -5, 2, 10});

        assertThat(map.raycast(0, 0, 1, 0, 20)).isCloseTo(6, within(1e-4f));
        assertThat(map.raycast(0, 0, 1, 0, 5)).isEqualTo(5);
        assertThat(map.raycast(0, 0, 0, 1, 18)).isEqualTo(18);
        assertThat(map.raycast(0, 0, -1, 0, 18)).isEqualTo(18);
        float d = (float) Math.sqrt(0.5);
        assertThat(map.raycast(4, 0, d, d, 20)).isCloseTo(2 / d, within(1e-3f));
    }

    /** Ворог рівно в точці гравця дає напрямок 0/0. Матч від цього не повинен зависнути. */
    @Test
    void raycastWithoutDirectionEnds() {
        GameMap map = map(new int[]{6, -5, 2, 10});

        assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                assertThat(map.raycast(0, 0, Float.NaN, Float.NaN, 20)).isEqualTo(20));
    }

    @Test
    void brokenMapsAreRejected() {
        assertThatThrownBy(() -> map(new int[]{6, -5, 2, 10}, new int[]{9, -5, 2, 10}))
                .hasMessageContaining("narrower");
        assertThatThrownBy(() -> map(new int[]{6, 6, 8, 2}, new int[]{6, 12, 8, 2}, new int[]{6, 8, 2, 4}, new int[]{12, 8, 2, 4}))
                .hasMessageContaining("cut off");
        assertThatThrownBy(() -> map(new int[]{1, 1, 2, 2})).hasMessageContaining("start area");
        assertThatThrownBy(() -> GameMap.parse("odd", List.of("..", "."))).hasMessageContaining("line 2");
        assertThatThrownBy(() -> GameMap.load("no-such-map")).hasMessageContaining("no-such-map");
    }

    @Test
    void shippedMapIsValidAndMatchesArena() {
        GameMap dungeon = GameMap.load("dungeon");

        assertThat(dungeon.halfSize).isEqualTo(50f);
        assertThat(dungeon.hash()).isNotZero();
        assertThat(dungeon.chestX.length).isBetween(20, GameMap.MAX_CHEST_SPOTS);
    }
}
