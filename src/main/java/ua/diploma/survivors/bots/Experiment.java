package ua.diploma.survivors.bots;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.message.SnapshotMessage;
import ua.diploma.survivors.protocol.token.Ed25519Keys;
import ua.diploma.survivors.protocol.transport.NetworkConditioner;

/**
 * Пакетний запуск експериментів (docs/EXPERIMENTS.md, §5).
 *
 * <p>Для кожного сценарію і кожного повтору: окремий процес game server-а з налаштуваннями
 * сценарію, боти, прогрів, вимірювання, зупинка. Результат — сирі CSV у
 * {@code experiments/results/<id>/<повтор>/}; таблиці й графіки з них робить {@code experiments/analyze.py}.
 *
 * <p>Бот №1 завжди грає без затримок і втрат: його снапшоти — «правда», з якою порівнюється,
 * що показали б екрани решти ботів. Решта ботів грають з мережею сценарію.
 *
 * <p>Повтор, у якого вже є {@code run.json}, пропускається: перерваний пакет можна просто запустити знову.
 */
public final class Experiment {

    /** Порти окремі від звичайного сервера: експерименти можна ганяти, поки працює Docker. */
    private static final int PORT = 7790;
    private static final int ADMIN_PORT = 8090;
    private static final Duration SERVER_START_TIMEOUT = Duration.ofSeconds(30);

    private Experiment() {
    }

    /** {@code gradlew experiment --args="experiments/scenarios --only a- --repeats 1"} */
    public static void main(String[] args) throws Exception {
        Path target = Path.of(args.length > 0 && !args[0].startsWith("--") ? args[0] : "experiments/scenarios");
        run(target, Main.parseOptions(args));
    }

    /** @param target один файл сценарію або папка з ними */
    static void run(Path target, Map<String, String> options) throws Exception {
        List<Path> scenarios;
        try (Stream<Path> files = Files.isDirectory(target) ? Files.list(target) : Stream.of(target)) {
            scenarios = files.filter(f -> f.toString().endsWith(".yaml")).sorted().toList();
        }
        String only = options.get("only");
        PrivateKey key = Ed25519Keys.readPrivate(DevTokens.DEFAULT_DIR.resolve(DevTokens.PRIVATE_FILE));
        for (Path file : scenarios) {
            Scenario scenario = Scenario.read(file, options);
            if (only != null && !scenario.id.contains(only)) {
                continue;
            }
            for (int repeat = 1; repeat <= scenario.repeats; repeat++) {
                Path out = Path.of(options.getOrDefault("out", "experiments/results"), scenario.id, String.valueOf(repeat));
                if (Files.exists(out.resolve("run.json"))) {
                    System.out.printf("%s #%d: already done%n", scenario.id, repeat);
                    continue;
                }
                System.out.printf("%s #%d: %d+%d s ...%n", scenario.id, repeat, scenario.warmup, scenario.measure);
                runOnce(scenario, repeat, out, key);
            }
        }
    }

    private static void runOnce(Scenario scenario, int repeat, Path out, PrivateKey key) throws Exception {
        Files.createDirectories(out);
        try (Stream<Path> old = Files.list(out)) {
            for (Path f : old.toList()) {
                Files.delete(f); // залишки перерваного запуску
            }
        }
        Map<String, String> env = scenario.serverEnvironment(out);
        Instant started = Instant.now();
        Process server = startServer(env, out);
        try {
            awaitHealthy(server);
            long origin = System.nanoTime();
            List<byte[]> tokens = DevTokens.issueForNewMatch(key, scenario.bots, "bot", scenario.heroes);
            List<BotClient> bots = new ArrayList<>();
            List<InterpolationProbe> probes = new ArrayList<>();
            for (int i = 0; i < scenario.bots; i++) {
                boolean reference = i == 0;
                NetworkConditioner.Settings net = reference ? NetworkConditioner.Settings.NONE
                        : new NetworkConditioner.Settings(scenario.latency, scenario.jitter, scenario.loss, 0,
                        scenario.seed + 1000L * repeat + i);
                String name = "bot-" + (i + 1);
                BotClient bot = new BotClient(name, new InetSocketAddress("127.0.0.1", PORT), tokens.get(i), net);
                InterpolationProbe probe = new InterpolationProbe(out, name, origin, scenario.tickRate,
                        scenario.snapshotInterval, !reference);
                bot.probe(probe);
                bots.add(bot);
                probes.add(probe);
                bot.start();
            }
            try (BufferedWriter csv = Files.newBufferedWriter(out.resolve("bots.csv"), StandardCharsets.UTF_8)) {
                csv.write("t_s,phase,bot,state,bytes_in,bytes_out,snapshots,rtt_ms,enemies\n");
                int total = scenario.warmup + scenario.measure;
                for (int s = 1; s <= total; s++) {
                    Thread.sleep(1_000);
                    for (BotClient bot : bots) {
                        SnapshotMessage snap = bot.lastSnapshot();
                        csv.write(String.format(Locale.ROOT, "%d,%s,%s,%s,%d,%d,%d,%.1f,%d%n", s,
                                s <= scenario.warmup ? "warmup" : "measure", bot.name(), bot.state(),
                                bot.bytesReceived(), bot.bytesSent(), bot.snapshotsReceived(), bot.pingRttMillis(),
                                snap == null ? 0 : snap.enemies().size()));
                    }
                    csv.flush();
                }
            }
            for (BotClient bot : bots) {
                bot.close();
            }
            for (InterpolationProbe probe : probes) {
                probe.close();
            }
            Thread.sleep(1_500); // остання секунда метрик сервера — на диск (MetricsSink скидає раз на секунду)
        } finally {
            server.destroy();
            server.waitFor();
        }
        try (Stream<Path> files = Files.list(out)) {
            for (Path f : files.filter(f -> f.getFileName().toString().startsWith("server-")).toList()) {
                Files.move(f, out.resolve("server.csv"));
            }
        }
        Files.writeString(out.resolve("run.json"), scenario.runJson(repeat, started, env));
    }

    private static Process startServer(Map<String, String> env, Path out) throws IOException {
        String java = ProcessHandle.current().info().command().orElse("java");
        ProcessBuilder builder = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                "ua.diploma.survivors.game.Main");
        builder.environment().keySet().removeIf(k -> k.startsWith("SURVIVORS_")); // лише налаштування сценарію
        builder.environment().putAll(env);
        builder.redirectErrorStream(true);
        builder.redirectOutput(out.resolve("server.log").toFile());
        return builder.start();
    }

    private static void awaitHealthy(Process server) throws Exception {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        HttpRequest health = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + ADMIN_PORT + "/health")).build();
        long deadline = System.nanoTime() + SERVER_START_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            if (!server.isAlive()) {
                throw new IllegalStateException("Game server exited with code " + server.exitValue() + ", see server.log");
            }
            try {
                if (http.send(health, HttpResponse.BodyHandlers.discarding()).statusCode() == 200) {
                    return;
                }
            } catch (IOException notYet) {
                // ще стартує
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("Game server did not start in " + SERVER_START_TIMEOUT);
    }

    /** Один файл {@code experiments/scenarios/*.yaml}. */
    private static final class Scenario {
        String id;
        int repeats;
        int warmup;
        int measure;
        int bots;
        long seed;
        int latency;
        int jitter;
        double loss;
        int tickRate;
        int snapshotInterval;
        List<Hero> heroes;
        Map<String, Object> server;

        @SuppressWarnings("unchecked")
        static Scenario read(Path file, Map<String, String> options) throws IOException {
            Map<String, Object> yaml;
            try (InputStream in = Files.newInputStream(file)) {
                yaml = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
            }
            Scenario s = new Scenario();
            s.id = (String) yaml.getOrDefault("id", file.getFileName().toString().replace(".yaml", ""));
            // Опції командного рядка — для швидкої перевірки: --repeats 1 --warmup 5 --measure 10.
            s.repeats = Integer.parseInt(options.getOrDefault("repeats", String.valueOf(yaml.getOrDefault("repeats", 5))));
            s.warmup = Integer.parseInt(options.getOrDefault("warmup", String.valueOf(yaml.getOrDefault("warmupSeconds", 20))));
            s.measure = Integer.parseInt(options.getOrDefault("measure", String.valueOf(yaml.getOrDefault("measureSeconds", 120))));
            s.bots = ((Number) yaml.getOrDefault("bots", 4)).intValue();
            s.seed = ((Number) yaml.getOrDefault("seed", 42)).longValue();
            Map<String, Object> net = (Map<String, Object>) yaml.getOrDefault("network", Map.of());
            s.latency = ((Number) net.getOrDefault("latencyMs", 0)).intValue();
            s.jitter = ((Number) net.getOrDefault("jitterMs", 0)).intValue();
            s.loss = ((Number) net.getOrDefault("lossPercent", 0)).doubleValue();
            s.heroes = ((List<String>) yaml.getOrDefault("heroes", List.of(Hero.DEFAULT.name()))).stream()
                    .map(h -> Hero.valueOf(h.toUpperCase(Locale.ROOT))).toList();
            s.server = (Map<String, Object>) yaml.getOrDefault("server", Map.of());
            Map<String, Object> simulation = (Map<String, Object>) s.server.getOrDefault("simulation", Map.of());
            s.tickRate = ((Number) simulation.getOrDefault("tickRate", 30)).intValue();
            s.snapshotInterval = ((Number) simulation.getOrDefault("snapshotInterval", 2)).intValue();
            return s;
        }

        /** {@code server.replication.mode: delta} → {@code SURVIVORS_REPLICATION_MODE=delta}. */
        @SuppressWarnings("unchecked")
        Map<String, String> serverEnvironment(Path out) {
            Map<String, String> env = new LinkedHashMap<>();
            env.put("SURVIVORS_NETWORK_PORT", String.valueOf(PORT));
            env.put("SURVIVORS_NETWORK_ADMIN_PORT", String.valueOf(ADMIN_PORT));
            env.put("SURVIVORS_METRICS_OUTPUT_DIR", out.toAbsolutePath().toString());
            env.put("SURVIVORS_BACKEND_SECRET", "");
            env.put("SURVIVORS_MATCH_DURATION_SECONDS", "3600"); // матч не має скінчитися посеред вимірювання
            server.forEach((section, values) -> ((Map<String, Object>) values).forEach((k, v) ->
                    env.put("SURVIVORS_" + snake(section) + "_" + snake(k), String.valueOf(v))));
            return env;
        }

        String runJson(int repeat, Instant started, Map<String, String> env) {
            StringBuilder json = new StringBuilder("{\n");
            json.append(String.format(Locale.ROOT, """
                      "id": "%s", "repeat": %d, "started": "%s",
                      "warmupSeconds": %d, "measureSeconds": %d, "bots": %d,
                      "network": {"latencyMs": %d, "jitterMs": %d, "lossPercent": %s},
                      "tickRate": %d, "snapshotInterval": %d,
                      "machine": {"os": "%s", "cpus": %d, "java": "%s", "maxHeapMb": %d},
                      "env": {""", id, repeat, started, warmup, measure, bots, latency, jitter, loss, tickRate,
                    snapshotInterval, System.getProperty("os.name"), Runtime.getRuntime().availableProcessors(),
                    System.getProperty("java.version"), Runtime.getRuntime().maxMemory() >> 20));
            json.append(String.join(", ", env.entrySet().stream()
                    .filter(e -> !e.getKey().endsWith("OUTPUT_DIR"))
                    .map(e -> "\"" + e.getKey() + "\": \"" + e.getValue() + "\"").toList()));
            return json.append("}\n}\n").toString();
        }

        private static String snake(String camel) {
            return camel.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT);
        }
    }
}
