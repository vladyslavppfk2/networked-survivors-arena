package ua.diploma.survivors.game;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Завантажує конфігурацію в порядку пріоритету (кожен наступний перевизначає попередній):
 * <ol>
 *   <li>{@code server-defaults.yaml} з classpath;</li>
 *   <li>YAML-файл, переданий через {@code --config};</li>
 *   <li>змінні середовища {@code SURVIVORS_<SECTION>_<KEY>} (camelCase → UPPER_SNAKE),
 *       напр. {@code replication.budgetBytes} → {@code SURVIVORS_REPLICATION_BUDGET_BYTES}.</li>
 * </ol>
 * Невідомі ключі у файлі вважаються помилкою — так одруківки в сценаріях експериментів не проходять непомітно.
 */
public final class ConfigLoader {

    static final String ENV_PREFIX = "SURVIVORS_";
    private static final String DEFAULTS_RESOURCE = "/server-defaults.yaml";

    private ConfigLoader() {
    }

    public static ServerConfig load(Path configFile, Map<String, String> env) {
        Map<String, String> values = flatten(readResource(DEFAULTS_RESOURCE));
        if (configFile != null) {
            Map<String, String> overrides = flatten(readFile(configFile));
            for (String key : overrides.keySet()) {
                if (!values.containsKey(key)) {
                    throw new ConfigException("Unknown config key '" + key + "' in " + configFile);
                }
            }
            values.putAll(overrides);
        }
        for (String key : values.keySet().toArray(String[]::new)) {
            String envValue = env.get(envName(key));
            if (envValue != null) {
                values.put(key, envValue);
            }
        }
        return bind(values);
    }

    static String envName(String key) {
        StringBuilder sb = new StringBuilder(ENV_PREFIX);
        for (char c : key.toCharArray()) {
            if (c == '.') {
                sb.append('_');
            } else if (Character.isUpperCase(c)) {
                sb.append('_').append(c);
            } else {
                sb.append(Character.toUpperCase(c));
            }
        }
        return sb.toString();
    }

    private static ServerConfig bind(Map<String, String> v) {
        Reader r = new Reader(v);
        return new ServerConfig(
                new ServerConfig.Network(
                        r.str("network.bindAddress"),
                        r.integer("network.port"),
                        r.integer("network.adminPort"),
                        r.integer("network.maxPacketsPerSecondPerAddress"),
                        r.integer("network.connectionTimeoutMs"),
                        r.integer("network.simulatedLatencyMs"),
                        r.integer("network.simulatedJitterMs"),
                        r.decimal("network.simulatedLossPercent"),
                        r.integer("network.simulationSeed")),
                new ServerConfig.Simulation(
                        r.integer("simulation.tickRate"),
                        r.integer("simulation.snapshotInterval"),
                        r.integer("simulation.maxMatches"),
                        (float) r.decimal("simulation.arenaHalfSize"),
                        r.str("simulation.map"),
                        r.integer("simulation.enemyCapacity"),
                        r.integer("simulation.projectileCapacity"),
                        r.integer("simulation.pickupCapacity")),
                new ServerConfig.Spawning(
                        r.enumeration("spawning.mode", ServerConfig.SpawnMode.class),
                        r.integer("spawning.frozenEnemies"),
                        r.integer("spawning.maxEnemies"),
                        r.integer("spawning.spawnPerTick"),
                        r.integer("spawning.waveSeconds")),
                new ServerConfig.MatchRules(
                        r.integer("match.readyTimeoutSeconds"),
                        r.integer("match.countdownSeconds"),
                        r.integer("match.durationSeconds"),
                        r.integer("match.endLingerSeconds"),
                        r.bool("match.invulnerablePlayers")),
                new ServerConfig.Replication(
                        r.enumeration("replication.mode", ServerConfig.ReplicationMode.class),
                        r.bool("replication.quantization"),
                        r.enumeration("replication.interest", ServerConfig.InterestMode.class),
                        r.enumeration("replication.priority", ServerConfig.PriorityMode.class),
                        r.integer("replication.budgetBytes"),
                        r.enumeration("replication.projectiles", ServerConfig.ProjectileReplication.class),
                        r.bool("replication.lagCompensation")),
                new ServerConfig.Auth(r.str("auth.publicKeyFile")),
                new ServerConfig.Backend(
                        r.str("backend.baseUrl"),
                        r.optional("backend.secret"),
                        r.str("backend.pendingResultsDir")),
                new ServerConfig.Metrics(r.bool("metrics.enabled"), r.str("metrics.outputDir")));
    }

    private record Reader(Map<String, String> values) {
        String str(String key) {
            String value = values.get(key);
            if (value == null || value.isBlank()) {
                throw new ConfigException("Missing config value: " + key);
            }
            return value.trim();
        }

        String optional(String key) {
            String value = values.get(key);
            return value == null ? "" : value.trim();
        }

        int integer(String key) {
            String value = str(key);
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException e) {
                throw new ConfigException(key + ": expected integer, got '" + value + "'");
            }
        }

        double decimal(String key) {
            String value = str(key);
            try {
                return Double.parseDouble(value);
            } catch (NumberFormatException e) {
                throw new ConfigException(key + ": expected number, got '" + value + "'");
            }
        }

        boolean bool(String key) {
            String value = str(key).toLowerCase(Locale.ROOT);
            return switch (value) {
                case "true", "on", "yes" -> true;
                case "false", "off", "no" -> false;
                default -> throw new ConfigException(key + ": expected boolean, got '" + value + "'");
            };
        }

        <E extends Enum<E>> E enumeration(String key, Class<E> type) {
            String value = str(key);
            // YAML 1.1 читає незакавичений `off` як boolean false — трактуємо його як OFF.
            if (value.equalsIgnoreCase("false")) {
                value = "off";
            }
            return ServerConfig.parseEnum(key, value, type);
        }
    }

    private static Map<String, Object> readResource(String name) {
        try (InputStream in = ConfigLoader.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new ConfigException("Missing classpath resource " + name);
            }
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8), name);
        } catch (IOException e) {
            throw new ConfigException("Cannot read " + name, e);
        }
    }

    private static Map<String, Object> readFile(Path file) {
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8), file.toString());
        } catch (IOException e) {
            throw new ConfigException("Cannot read config file " + file, e);
        }
    }

    private static Map<String, Object> parse(String yaml, String source) {
        // SafeConstructor: YAML не може створювати довільні Java-об'єкти.
        Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
        if (root == null) {
            return Map.of();
        }
        if (!(root instanceof Map<?, ?> map)) {
            throw new ConfigException(source + ": root must be a mapping");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((k, val) -> result.put(String.valueOf(k), val));
        return result;
    }

    private static Map<String, String> flatten(Map<String, Object> tree) {
        Map<String, String> out = new LinkedHashMap<>();
        flattenInto("", tree, out);
        return out;
    }

    private static void flattenInto(String prefix, Map<?, ?> node, Map<String, String> out) {
        node.forEach((k, value) -> {
            String key = prefix.isEmpty() ? String.valueOf(k) : prefix + "." + k;
            if (value instanceof Map<?, ?> child) {
                flattenInto(key, child, out);
            } else {
                out.put(key, value == null ? null : String.valueOf(value));
            }
        });
    }
}
