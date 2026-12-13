package ua.diploma.survivors.game;

import java.util.Locale;
import ua.diploma.survivors.protocol.transport.NetworkConditioner;

/**
 * Незмінна конфігурація сервера. Завантажується {@link ConfigLoader}.
 *
 * <p>Перевірки діапазонів живуть прямо в конструкторах record-ів: неможливо створити
 * конфіг із tickRate = 0, навіть якщо хтось збере його вручну в тесті.
 */
public record ServerConfig(
        Network network,
        Simulation simulation,
        Spawning spawning,
        MatchRules match,
        Replication replication,
        Auth auth,
        Backend backend,
        Metrics metrics) {

    public record Network(
            String bindAddress,
            int port,
            int adminPort,
            int maxPacketsPerSecondPerAddress,
            int connectionTimeoutMs,
            int simulatedLatencyMs,
            int simulatedJitterMs,
            double simulatedLossPercent,
            int simulationSeed) {

        public Network {
            requirePort("network.port", port);
            requirePort("network.adminPort", adminPort);
            requireRange("network.maxPacketsPerSecondPerAddress", maxPacketsPerSecondPerAddress, 1, 10_000);
            requireRange("network.connectionTimeoutMs", connectionTimeoutMs, 500, 600_000);
            requireRange("network.simulatedLatencyMs", simulatedLatencyMs, 0, 5_000);
            requireRange("network.simulatedJitterMs", simulatedJitterMs, 0, simulatedLatencyMs);
            if (simulatedLossPercent < 0 || simulatedLossPercent > 100) {
                throw new ConfigException("network.simulatedLossPercent must be in [0, 100]");
            }
        }

        public NetworkConditioner.Settings conditionerSettings() {
            return new NetworkConditioner.Settings(
                    simulatedLatencyMs, simulatedJitterMs, simulatedLossPercent, 0, simulationSeed);
        }
    }

    /** @param map назва карти зі стінами (ресурс {@code maps/<назва>.txt}) або {@code none} — арена без перешкод */
    public record Simulation(
            int tickRate,
            int snapshotInterval,
            int maxMatches,
            float arenaHalfSize,
            String map,
            int enemyCapacity,
            int projectileCapacity,
            int pickupCapacity) {

        public Simulation {
            requireRange("simulation.tickRate", tickRate, 1, 128);
            requireRange("simulation.snapshotInterval", snapshotInterval, 1, 64);
            requireRange("simulation.maxMatches", maxMatches, 1, 64);
            // Id сутності на дроті — u16, більше слотів адресувати неможливо.
            requireRange("simulation.enemyCapacity", enemyCapacity, 1, 65_535);
            requireRange("simulation.projectileCapacity", projectileCapacity, 1, 65_535);
            requireRange("simulation.pickupCapacity", pickupCapacity, 1, 65_535);
            // Межа квантизації позицій — ±512 м (NETWORK_PROTOCOL.md §5.4), арена має влазити.
            if (arenaHalfSize < 5 || arenaHalfSize > 500) {
                throw new ConfigException("simulation.arenaHalfSize must be in [5, 500]");
            }
        }

        public boolean hasMap() {
            return !map.equalsIgnoreCase("none");
        }

        public double snapshotRateHz() {
            return (double) tickRate / snapshotInterval;
        }

        public float tickSeconds() {
            return 1f / tickRate;
        }
    }

    /**
     * Звідки беруться вороги.
     *
     * @param mode           {@code waves} — звичайна гра; {@code frozen} — стала кількість ворогів
     *                       для експериментів (EXPERIMENTS.md §3): навантаження не дрейфує з хвилями
     * @param frozenEnemies  скільки ворогів тримати в режимі frozen
     * @param maxEnemies     стеля одночасно живих ворогів у режимі waves
     * @param spawnPerTick   скільки максимум ворогів з'являється за тік (щоб не «вистрибував» натовп)
     * @param waveSeconds    тривалість хвилі
     */
    public record Spawning(SpawnMode mode, int frozenEnemies, int maxEnemies, int spawnPerTick, int waveSeconds) {
        public Spawning {
            requireRange("spawning.frozenEnemies", frozenEnemies, 0, 65_535);
            requireRange("spawning.maxEnemies", maxEnemies, 0, 65_535);
            requireRange("spawning.spawnPerTick", spawnPerTick, 0, 1_000);
            requireRange("spawning.waveSeconds", waveSeconds, 1, 3_600);
        }
    }

    /**
     * Правила життєвого циклу матчу (GAME_SERVER.md §10).
     *
     * @param invulnerablePlayers гравці не отримують шкоди — для навантажувальних тестів,
     *                            де боти мають «прожити» весь замір
     */
    public record MatchRules(
            int readyTimeoutSeconds,
            int countdownSeconds,
            int durationSeconds,
            int endLingerSeconds,
            boolean invulnerablePlayers) {

        public MatchRules {
            requireRange("match.readyTimeoutSeconds", readyTimeoutSeconds, 0, 600);
            requireRange("match.countdownSeconds", countdownSeconds, 0, 60);
            requireRange("match.durationSeconds", durationSeconds, 1, 24 * 3_600);
            requireRange("match.endLingerSeconds", endLingerSeconds, 0, 60);
        }
    }

    public record Replication(
            ReplicationMode mode,
            boolean quantization,
            InterestMode interest,
            PriorityMode priority,
            int budgetBytes,
            ProjectileReplication projectiles,
            boolean lagCompensation) {

        public Replication {
            requireRange("replication.budgetBytes", budgetBytes, 200, 64 * 1180);
        }

        /**
         * Бітова маска для CONNECT_ACCEPT: клієнт за нею вибирає, як декодувати снапшоти.
         * Порядок бітів зафіксовано в NETWORK_PROTOCOL.md §3.2.
         */
        public int flags() {
            int flags = 0;
            if (quantization) {
                flags |= 1;
            }
            if (mode == ReplicationMode.DELTA) {
                flags |= 1 << 1;
            }
            if (interest == InterestMode.GRID) {
                flags |= 1 << 2;
            }
            if (projectiles == ProjectileReplication.EVENTS) {
                flags |= 1 << 3;
            }
            if (lagCompensation) {
                flags |= 1 << 4;
            }
            if (priority == PriorityMode.ACCUMULATOR) {
                flags |= 1 << 5;
            }
            return flags;
        }
    }

    public record Auth(String publicKeyFile) {
    }

    /**
     * @param secret            спільний з backend-ом секрет; порожній — звіти вимкнено
     * @param pendingResultsDir де чекають звіти, які ще не вдалося доставити
     */
    public record Backend(String baseUrl, String secret, String pendingResultsDir) {

        public boolean enabled() {
            return !secret.isEmpty();
        }

        /** Секрет не має потрапити в лог разом з рештою конфігурації. */
        @Override
        public String toString() {
            return "Backend[baseUrl=" + baseUrl + ", enabled=" + enabled() + "]";
        }
    }

    public record Metrics(boolean enabled, String outputDir) {
    }

    public enum SpawnMode { WAVES, FROZEN }

    public enum ReplicationMode { FULL, DELTA }

    public enum InterestMode { OFF, GRID }

    public enum PriorityMode { OFF, ACCUMULATOR }

    public enum ProjectileReplication { STATE, EVENTS }

    static <E extends Enum<E>> E parseEnum(String key, String value, Class<E> type) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ConfigException(key + ": unknown value '" + value + "'");
        }
    }

    private static void requirePort(String key, int port) {
        requireRange(key, port, 0, 65_535);
    }

    private static void requireRange(String key, int value, int min, int max) {
        if (value < min || value > max) {
            throw new ConfigException(key + " must be in [" + min + ", " + max + "], got " + value);
        }
    }
}
