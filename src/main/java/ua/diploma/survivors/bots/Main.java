package ua.diploma.survivors.bots;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.message.SnapshotMessage;
import ua.diploma.survivors.protocol.token.Ed25519Keys;
import ua.diploma.survivors.protocol.transport.NetworkConditioner;

/**
 * Консольний інструмент розробника.
 *
 * <pre>
 * gen-keys [--force]
 *     згенерувати dev-ключі для connect token-ів у dev-keys/
 *
 * bots [--server 127.0.0.1:7777] [--count 2] [--seconds 30]
 *      [--latency 0] [--jitter 0] [--loss 0] [--seed 1]
 *     запустити N ботів в одному матчі і щосекунди друкувати їхній стан
 *
 * bots --backend http://127.0.0.1:8080 [--count 2] [--seconds 30] ...
 *     те саме, але через backend: акаунти, лобі, квитки, а наприкінці — результат з бази.
 *     Код виходу 1, якщо матч так і не з'явився в історії
 *
 * experiment [experiments/scenarios] [--only текст] [--repeats N] [--warmup S] [--measure S]
 *     прогнати сценарії експериментів (docs/EXPERIMENTS.md), результати — в experiments/results
 * </pre>
 *
 * Запуск через Gradle (з кореня репозиторію):
 * {@code gradlew bots --args="--count 4 --latency 50 --loss 3"}
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        // «bots» — команда за замовчуванням: gradlew bots --args="--count 3" не повторює слово двічі.
        String command = args.length == 0 || args[0].startsWith("--") ? "bots" : args[0];
        Map<String, String> options = parseOptions(args);
        switch (command) {
            case "gen-keys" -> {
                DevTokens.generateKeys(DevTokens.DEFAULT_DIR, options.containsKey("force"));
                System.out.println("Keys written to " + DevTokens.DEFAULT_DIR.toAbsolutePath());
            }
            case "bots" -> runBots(options);
            case "experiment" -> Experiment.run(
                    Path.of(args.length > 1 && !args[1].startsWith("--") ? args[1] : "experiments/scenarios"), options);
            default -> usage();
        }
    }

    private static void runBots(Map<String, String> options) throws Exception {
        int count = Integer.parseInt(options.getOrDefault("count", "2"));
        int seconds = Integer.parseInt(options.getOrDefault("seconds", "30"));
        NetworkConditioner.Settings network = new NetworkConditioner.Settings(
                Integer.parseInt(options.getOrDefault("latency", "0")),
                Integer.parseInt(options.getOrDefault("jitter", "0")),
                Double.parseDouble(options.getOrDefault("loss", "0")),
                0,
                Long.parseLong(options.getOrDefault("seed", "1")));

        List<Hero> heroes = Arrays.stream(options.getOrDefault("heroes", Hero.DEFAULT.name()).split(","))
                .map(name -> Hero.valueOf(name.trim().toUpperCase(Locale.ROOT))).toList();

        String backendUrl = options.get("backend");
        if (backendUrl == null) {
            String[] hostPort = options.getOrDefault("server", "127.0.0.1:7777").split(":");
            InetSocketAddress server = new InetSocketAddress(hostPort[0], Integer.parseInt(hostPort[1]));
            PrivateKey key = Ed25519Keys.readPrivate(DevTokens.DEFAULT_DIR.resolve(DevTokens.PRIVATE_FILE));
            play(server, DevTokens.issueForNewMatch(key, count, "bot", heroes), seconds, network);
            return;
        }

        try (BackendClient backend = new BackendClient(backendUrl)) {
            List<BackendClient.Account> accounts = backend.registerAccounts(count);
            List<BackendClient.Ticket> tickets = backend.startMatch(accounts, heroes);
            System.out.println("Backend: " + count + " accounts registered, match started from a lobby");
            play(tickets.getFirst().server(), tickets.stream().map(BackendClient.Ticket::connectToken).toList(),
                    seconds, network);

            for (BackendClient.Account account : accounts) {
                // Якщо бої не дограли, сервер ще 10 с чекає на повернення гравців і лише тоді звітує.
                JsonNode match = backend.awaitLastMatch(account, Duration.ofSeconds(20));
                if (match == null) {
                    System.out.println(account.username() + ": NO RESULT in the database");
                    System.exit(1);
                }
                System.out.println(account.username() + ": saved match " + match);
                System.out.println("  stats " + backend.get("players/" + account.userId() + "/stats", account));
            }
        }
    }

    private static void play(InetSocketAddress server, List<byte[]> tokens, int seconds,
                             NetworkConditioner.Settings network) throws Exception {
        int count = tokens.size();
        List<BotClient> bots = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            BotClient bot = new BotClient("bot-" + (i + 1), server, tokens.get(i), network);
            bots.add(bot);
            bot.start();
        }
        System.out.printf("Started %d bots against %s, network: %s%n", count, server, network);

        for (int s = 1; s <= seconds; s++) {
            Thread.sleep(1_000);
            StringBuilder line = new StringBuilder(String.format("[%3ds]", s));
            for (BotClient bot : bots) {
                SnapshotMessage snap = bot.lastSnapshot();
                line.append(String.format(Locale.ROOT, "  %s %s snaps=%d rtt=%.0fms in=%.1fKB",
                        bot.name(), bot.state(), bot.snapshotsReceived(), bot.pingRttMillis(),
                        bot.bytesReceived() / 1024.0));
                if (snap != null) {
                    line.append(" players=").append(snap.players().size())
                            .append(" enemies=").append(snap.enemies().size())
                            .append(" kills=").append(bot.kills())
                            .append(" lvl=").append(myLevel(bot, snap));
                }
            }
            System.out.println(line);
        }
        for (BotClient bot : bots) {
            if (bot.matchEnd() != null) {
                System.out.println(bot.name() + ": " + bot.matchEnd());
            }
            bot.close();
        }
    }

    private static int myLevel(BotClient bot, SnapshotMessage snapshot) {
        return snapshot.players().stream()
                .filter(p -> p.clientIndex() == bot.clientIndex())
                .mapToInt(SnapshotMessage.PlayerState::level)
                .findFirst()
                .orElse(0);
    }

    static Map<String, String> parseOptions(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--")) {
                String key = args[i].substring(2);
                boolean hasValue = i + 1 < args.length && !args[i + 1].startsWith("--");
                options.put(key, hasValue ? args[++i] : "true");
            }
        }
        return options;
    }

    private static void usage() {
        System.out.println("""
                Usage:
                  gen-keys [--force]
                  experiment [file-or-dir] [--only TEXT] [--repeats N] [--warmup S] [--measure S]
                  bots [--server host:port | --backend URL] [--count N] [--seconds S] [--heroes knight,archer,mage,dwarf] [--latency MS] [--jitter MS] [--loss PCT] [--seed N]
                """);
    }
}
