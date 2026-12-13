package ua.diploma.survivors.game.sim;

import java.util.SplittableRandom;

/**
 * Сундуки матчу. Місця задано на карті, а які з них зараз зайняті — вирішує випадок.
 *
 * <p>Щоб відкрити сундук, треба {@link #OPEN_SECONDS} постояти поруч: натовп не дає робити це
 * безкарно, а окрема кнопка не потрібна. Якщо відійти, прогрес потроху спадає, як і з підйомом товариша.
 */
final class Chests {

    static final int ACTIVE = 7;
    static final float OPEN_SECONDS = 2f;
    static final float OPEN_RADIUS = 1.5f;
    /** Ближче за стільки метрів до гравця новий сундук не з'являється: по нього треба піти. */
    private static final float MIN_SPAWN_DISTANCE = 12f;

    private final GameMap map;
    private final int[] progress;
    /** Біт i — на місці i стоїть сундук. У такому ж вигляді це йде клієнтам. */
    private int mask;

    Chests(GameMap map) {
        this.map = map;
        this.progress = new int[map.chestX.length];
    }

    int mask() {
        return mask;
    }

    /** Доповнює кількість сундуків до {@link #ACTIVE}. @return чи щось з'явилося */
    boolean refill(PlayerEntity[] players, SplittableRandom random) {
        int before = mask;
        while (Integer.bitCount(mask) < ACTIVE) {
            int candidates = 0;
            int chosen = -1;
            for (int i = 0; i < progress.length; i++) {
                // Вибір одного з невідомої кількості: i-й кандидат витісняє попередній з шансом 1/i.
                if ((mask & 1 << i) == 0 && farFromPlayers(i, players) && random.nextInt(++candidates) == 0) {
                    chosen = i;
                }
            }
            if (chosen < 0) {
                break;
            }
            mask |= 1 << chosen;
            progress[chosen] = 0;
        }
        return mask != before;
    }

    /** Один тік біля сундука. @return гравець, який щойно його відкрив, або {@code null} */
    PlayerEntity update(int spot, PlayerEntity[] players, int openTicks) {
        PlayerEntity opener = null;
        for (PlayerEntity player : players) {
            if (player != null && player.isAlive() && near(spot, player, OPEN_RADIUS)) {
                opener = player;
                break;
            }
        }
        if (opener == null) {
            progress[spot] = Math.max(0, progress[spot] - 1);
            return null;
        }
        if (++progress[spot] < openTicks) {
            return null;
        }
        mask &= ~(1 << spot);
        return opener;
    }

    private boolean farFromPlayers(int spot, PlayerEntity[] players) {
        for (PlayerEntity player : players) {
            if (player != null && near(spot, player, MIN_SPAWN_DISTANCE)) {
                return false;
            }
        }
        return true;
    }

    private boolean near(int spot, PlayerEntity player, float radius) {
        float dx = player.posX - map.chestX[spot];
        float dy = player.posY - map.chestY[spot];
        return dx * dx + dy * dy <= radius * radius;
    }
}
