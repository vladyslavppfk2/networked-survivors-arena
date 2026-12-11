package ua.diploma.survivors.server.sim.wave;

import java.util.SplittableRandom;
import ua.diploma.survivors.server.config.ServerConfig;
import ua.diploma.survivors.server.sim.enemy.EnemyArchetype;

/**
 * Режисер хвиль: вирішує, скільки ворогів має бути на арені, яких саме і наскільки вони живучі.
 *
 * <p>Складність росте трьома способами одночасно:
 * <ul>
 *   <li>більше ворогів: {@code 12 + 10 × (хвиля − 1)}, але не більше {@code spawning.maxEnemies};</li>
 *   <li>нові типи: бігуни з 2-ї хвилі, рій з 3-ї, громили з 4-ї;</li>
 *   <li>товстіші вороги: HP × {@code (1 + 0,2 × (хвиля − 1))}.</li>
 * </ul>
 * У режимі {@code frozen} хвиль немає: на арені завжди рівно {@code frozenEnemies} ворогів
 * базової сили — для експериментів, де навантаження має бути сталим.
 */
public final class WaveDirector {

    private final ServerConfig.Spawning settings;
    private final int waveTicks;
    private int wave;
    private int waveStartRunningTick;

    public WaveDirector(ServerConfig.Spawning settings, int tickRate) {
        this.settings = settings;
        this.waveTicks = settings.waveSeconds() * tickRate;
    }

    public boolean frozen() {
        return settings.mode() == ServerConfig.SpawnMode.FROZEN;
    }

    /**
     * Викликається щотіку гри.
     *
     * @param runningTick скільки тіків уже триває бій (з 1)
     * @return {@code true}, якщо саме зараз почалась нова хвиля
     */
    public boolean update(int runningTick) {
        if (frozen()) {
            return false;
        }
        if (wave == 0 || runningTick - waveStartRunningTick >= waveTicks) {
            wave++;
            waveStartRunningTick = runningTick;
            return true;
        }
        return false;
    }

    /** Номер поточної хвилі (0 — бій ще не почався або режим frozen). */
    public int wave() {
        return wave;
    }

    public int targetAlive() {
        if (frozen()) {
            return settings.frozenEnemies();
        }
        return Math.min(settings.maxEnemies(), 12 + 10 * (wave - 1));
    }

    public float hpMultiplier() {
        return frozen() ? 1f : 1 + 0.2f * (wave - 1);
    }

    /** Випадковий тип з ваг поточної хвилі. */
    public EnemyArchetype pickArchetype(SplittableRandom random) {
        if (frozen()) {
            return random.nextInt(4) == 0 ? EnemyArchetype.RUNNER : EnemyArchetype.GRUNT;
        }
        int grunt = 6;
        int runner = wave >= 2 ? 3 : 0;
        int swarm = wave >= 3 ? 2 : 0;
        int brute = wave >= 4 ? 1 : 0;
        int roll = random.nextInt(grunt + runner + swarm + brute);
        if ((roll -= grunt) < 0) {
            return EnemyArchetype.GRUNT;
        }
        if ((roll -= runner) < 0) {
            return EnemyArchetype.RUNNER;
        }
        if ((roll -= swarm) < 0) {
            return EnemyArchetype.SWARMER;
        }
        return EnemyArchetype.BRUTE;
    }

    /** Рій приходить зграєю — так він і виглядає як рій, а не як кілька загублених комах. */
    public static int packSize(EnemyArchetype type) {
        return type == EnemyArchetype.SWARMER ? 5 : 1;
    }
}
