package ua.diploma.survivors.bots;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.security.KeyPair;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import ua.diploma.survivors.game.ConfigLoader;
import ua.diploma.survivors.game.GameServer;
import ua.diploma.survivors.game.sim.HeroStats;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;
import ua.diploma.survivors.protocol.message.GameplayMessages.Outcome;
import ua.diploma.survivors.protocol.message.GameplayMessages.UpgradeApplied;
import ua.diploma.survivors.protocol.message.GameplayMessages.WaveStarted;
import ua.diploma.survivors.protocol.message.LifecycleMessages.MatchPhase;
import ua.diploma.survivors.protocol.message.LifecycleMessages.MatchState;
import ua.diploma.survivors.protocol.message.LifecycleMessages.PlayerJoined;
import ua.diploma.survivors.protocol.message.LifecycleMessages.PlayerLeft;
import ua.diploma.survivors.protocol.message.ReliableMessage;
import ua.diploma.survivors.protocol.message.ReliableMessageType;
import ua.diploma.survivors.protocol.message.SnapshotMessage;
import ua.diploma.survivors.protocol.packet.DisconnectReason;
import ua.diploma.survivors.protocol.token.Ed25519Keys;
import ua.diploma.survivors.protocol.transport.NetworkConditioner;

/**
 * Справжній game server + справжні боти через справжній UDP на localhost.
 * Мережа на боці ботів навмисно погана: 50 мс в кожен бік і 5 % втрат.
 *
 * <p>Цей тест — критерій завершення Phase 3 (DEVELOPMENT_ROADMAP.md): з'єднання тримається,
 * снапшоти приходять, надійні повідомлення доходять усі і по порядку. З Phase 5 до нього
 * додався повний короткий матч: відлік → хвилі → апгрейди → MATCH_END → відключення.
 *
 * <p>Гравці в тестах невразливі: інакше результат залежав би від того, як вдало боти відбиваються,
 * і тест іноді падав би без жодної помилки в коді.
 */
@Timeout(60)
class BotServerIntegrationTest {

    private static final NetworkConditioner.Settings BAD_NETWORK =
            new NetworkConditioner.Settings(50, 5, 5, 0, 42);

    private final KeyPair keys = Ed25519Keys.generate();
    private GameServer server;
    private InetSocketAddress serverAddress;

    @BeforeEach
    void startServer() throws Exception {
        startServer(Map.of());
    }

    private void startServer(Map<String, String> overrides) throws Exception {
        if (server != null) {
            server.close();
        }
        Map<String, String> env = new HashMap<>(Map.of(
                "SURVIVORS_NETWORK_BIND_ADDRESS", "127.0.0.1",
                "SURVIVORS_NETWORK_PORT", "0",
                "SURVIVORS_NETWORK_ADMIN_PORT", "0",
                "SURVIVORS_METRICS_ENABLED", "false",
                "SURVIVORS_MATCH_INVULNERABLE_PLAYERS", "true",
                "SURVIVORS_MATCH_COUNTDOWN_SECONDS", "1"));
        env.putAll(overrides);
        server = new GameServer(ConfigLoader.load(null, env), keys.getPublic());
        server.start();
        serverAddress = new InetSocketAddress("127.0.0.1", server.udpAddress().getPort());
    }

    @AfterEach
    void stopServer() throws Exception {
        server.close();
    }

    @Test
    void mapWithWallsTellsPlayersWhereChestsAre() throws Exception {
        startServer(Map.of("SURVIVORS_SIMULATION_MAP", "dungeon"));
        byte[] token = DevTokens.issueForNewMatch(keys.getPrivate(), 1, "bot").getFirst();
        try (BotClient bot = new BotClient("bot-1", serverAddress, token, BAD_NETWORK)) {
            bot.start();
            awaitTrue("chests are announced", Duration.ofSeconds(10), () ->
                    bot.reliableReceived().stream().anyMatch(m -> m.type() == ReliableMessageType.CHESTS));
            awaitTrue("enemies find their way to the bot", Duration.ofSeconds(25), () -> bot.kills() >= 3);
        }
    }

    @Test
    void twoBotsPlayTogetherOverLossyNetwork() throws Exception {
        List<byte[]> tokens = DevTokens.issueForNewMatch(keys.getPrivate(), 2, "bot",
                List.of(Hero.ARCHER, Hero.KNIGHT));
        try (BotClient first = new BotClient("bot-1", serverAddress, tokens.get(0), BAD_NETWORK);
             BotClient second = new BotClient("bot-2", serverAddress, tokens.get(1), BAD_NETWORK)) {
            first.start();
            second.start();

            awaitTrue("both bots connected and see each other", Duration.ofSeconds(15), () ->
                    seesPlayers(first, 2) && seesPlayers(second, 2));
            // Обидва з ростера готові → відлік 1 с → бій.
            awaitTrue("match is running", Duration.ofSeconds(10), () -> phaseOf(first) == MatchPhase.RUNNING);

            // Даємо пограти кілька секунд, щоб назбиралась статистика.
            long snapshotsBefore = first.snapshotsReceived();
            Thread.sleep(3_000);
            long snapshots = first.snapshotsReceived() - snapshotsBefore;

            // 15 снапшотів/с × 3 с = 45, мінус ~5 % втрат і невеликий запас на планувальник.
            assertThat(snapshots).isBetween(30L, 50L);

            // RTT ≈ 2 × 50 мс емульованої затримки (емулює лише бот, сервер — чесний).
            assertThat(first.pingRttMillis()).isBetween(70.0, 250.0);

            // Вороги є, і боти їх убивають: повний цикл «постріл → влучання → смерть → подія».
            awaitTrue("enemies are spawned", Duration.ofSeconds(5), () -> !first.lastSnapshot().enemies().isEmpty());
            awaitTrue("bots kill some enemies", Duration.ofSeconds(15), () -> first.kills() + second.kills() >= 3);

            // Сервер справді рухає гравця за командами: бот іде по колу.
            SnapshotMessage.PlayerState me = myState(first);
            assertThat(Math.hypot(me.posX() - (-2f), me.posY() - (-2f))).isGreaterThan(1.0);
            assertThat(first.lastSnapshot().lastProcessedInput()).isPositive();

            // Надійні повідомлення: спершу стан матчу (ще очікування), потім — про другого гравця.
            List<ReliableMessage> messages = first.reliableReceived();
            assertThat(messages.get(0).type()).isEqualTo(ReliableMessageType.MATCH_STATE);
            assertThat(MatchState.decode(messages.get(0).data()).phase()).isEqualTo(MatchPhase.WAITING_FOR_PLAYERS);
            assertThat(messages).anySatisfy(m -> {
                assertThat(m.type()).isEqualTo(ReliableMessageType.PLAYER_JOINED);
                assertThat(PlayerJoined.decode(m.data()).clientIndex()).isEqualTo(second.clientIndex());
                assertThat(PlayerJoined.decode(m.data()).loadout().hero()).isEqualTo(Hero.KNIGHT);
            });
            assertThat(messages).as("player is told about their own hero too").anySatisfy(m -> {
                assertThat(m.type()).isEqualTo(ReliableMessageType.PLAYER_JOINED);
                assertThat(PlayerJoined.decode(m.data()).clientIndex()).isEqualTo(first.clientIndex());
            });
            assertThat(messages).extracting(ReliableMessage::id)
                    .as("delivered exactly once and in order")
                    .isSorted()
                    .doesNotHaveDuplicates();

            // Другий виходить — перший має про це дізнатися, попри втрати.
            second.close();
            awaitTrue("first bot is told that the second one left", Duration.ofSeconds(10), () ->
                    first.reliableReceived().stream().anyMatch(m -> m.type() == ReliableMessageType.PLAYER_LEFT));
            ReliableMessage left = first.reliableReceived().stream()
                    .filter(m -> m.type() == ReliableMessageType.PLAYER_LEFT).findFirst().orElseThrow();
            assertThat(PlayerLeft.decode(left.data()).reason()).isEqualTo(DisconnectReason.CLIENT_QUIT);
            awaitTrue("snapshots now contain one player", Duration.ofSeconds(5), () -> seesPlayers(first, 1));
        }
    }

    /**
     * Сотні ворогів у режимі full не влазять в один пакет: сервер ріже снапшот на фрагменти,
     * бот збирає їх назад.
     */
    @Test
    void largeWorldIsDeliveredInFragments() throws Exception {
        startServer(Map.of(
                "SURVIVORS_SPAWNING_MODE", "frozen",
                "SURVIVORS_SPAWNING_FROZEN_ENEMIES", "400",
                "SURVIVORS_SPAWNING_SPAWN_PER_TICK", "100"));
        byte[] token = DevTokens.issueForNewMatch(keys.getPrivate(), 1, "bot").get(0);
        try (BotClient bot = new BotClient("bot", serverAddress, token, NetworkConditioner.Settings.NONE)) {
            bot.start();
            // Бот відстрілює ворогів, тож чекаємо «майже всіх», а не рівно 400.
            awaitTrue("bot sees a large crowd", Duration.ofSeconds(10), () ->
                    bot.lastSnapshot() != null && bot.lastSnapshot().enemies().size() >= 350);
            long before = bot.snapshotsReceived();
            Thread.sleep(1_000);
            assertThat(bot.snapshotsReceived() - before).as("fragmented snapshots per second").isBetween(10L, 16L);
        }
    }

    /**
     * Критерій Phase 6: усі техніки реплікації ввімкнені разом, 1000 ворогів, погана мережа.
     * Снапшоти вміщуються в бюджет (без фрагментів), боти не розсинхронізуються (снапшотів
     * без baseline — одиниці), бачать лише ворогів поблизу і отримують снаряди подіями.
     */
    @Test
    void allReplicationTechniquesTogetherKeepBotsInSync() throws Exception {
        Map<String, String> env = new HashMap<>();
        env.put("SURVIVORS_REPLICATION_MODE", "delta");
        env.put("SURVIVORS_REPLICATION_QUANTIZATION", "true");
        env.put("SURVIVORS_REPLICATION_INTEREST", "grid");
        env.put("SURVIVORS_REPLICATION_PRIORITY", "accumulator");
        env.put("SURVIVORS_REPLICATION_PROJECTILES", "events");
        env.put("SURVIVORS_REPLICATION_LAG_COMPENSATION", "true");
        env.put("SURVIVORS_SPAWNING_MODE", "frozen");
        env.put("SURVIVORS_SPAWNING_FROZEN_ENEMIES", "1000");
        env.put("SURVIVORS_SPAWNING_SPAWN_PER_TICK", "200");
        startServer(env);
        List<byte[]> tokens = DevTokens.issueForNewMatch(keys.getPrivate(), 2, "bot");
        try (BotClient first = new BotClient("bot-1", serverAddress, tokens.get(0), BAD_NETWORK);
             BotClient second = new BotClient("bot-2", serverAddress, tokens.get(1), BAD_NETWORK)) {
            first.start();
            second.start();
            awaitTrue("match is running", Duration.ofSeconds(15), () -> phaseOf(first) == MatchPhase.RUNNING);
            awaitTrue("crowd arrives", Duration.ofSeconds(10), () ->
                    first.lastSnapshot() != null && first.lastSnapshot().enemies().size() > 100);

            long before = first.snapshotsReceived();
            Thread.sleep(4_000);
            long perSecond = (first.snapshotsReceived() - before) / 4;

            assertThat(perSecond).as("one packet per snapshot, ~15/s minus loss").isBetween(11L, 16L);
            assertThat(first.lastSnapshot().baselineTick()).as("delta from acknowledged baseline").isPositive();
            assertThat(first.snapshotsWithoutBaseline() + second.snapshotsWithoutBaseline()).isLessThan(5);
            assertThat(first.lastSnapshot().projectiles()).as("projectiles come as events").isEmpty();
            assertThat(first.projectileSpawnEvents()).isPositive();
            awaitTrue("bots kill enemies", Duration.ofSeconds(10), () -> first.kills() + second.kills() >= 3);

            // Зона інтересу. Точну межу (22/26 м з гістерезисом) перевіряє ClientReplicatorTest; тут же
            // частина позицій у клієнта трохи застаріла (бюджет: оновлення чекають черги), а бот тим
            // часом відійшов, тож перевіряємо грубо — далеких ворогів клієнт не бачить зовсім.
            SnapshotMessage snapshot = first.lastSnapshot();
            SnapshotMessage.PlayerState me = myState(first);
            assertThat(snapshot.enemies()).allSatisfy(e ->
                    assertThat(Math.hypot(e.posX() - me.posX(), e.posY() - me.posY())).isLessThan(40.0));
        }
    }

    /**
     * Гравець вийшов посеред матчу і повернувся: він той самий герой, і клієнт одразу знає
     * рівні апгрейдів — без них він рахував би свою швидкість неправильно.
     */
    @Test
    void returningPlayerIsToldHeroAndUpgrades() throws Exception {
        List<byte[]> tokens = DevTokens.issueForNewMatch(keys.getPrivate(), 2, "bot",
                List.of(Hero.ARCHER, Hero.KNIGHT));
        try (BotClient stays = new BotClient("bot-1", serverAddress, tokens.get(0), NetworkConditioner.Settings.NONE)) {
            stays.start();
            Map<Integer, Integer> before;
            try (BotClient leaves = new BotClient("bot-2", serverAddress, tokens.get(1), NetworkConditioner.Settings.NONE)) {
                leaves.start();
                awaitTrue("knight got an upgrade", Duration.ofSeconds(60), () -> leaves.upgradesChosen() >= 1
                        && upgradesOf(leaves).values().stream().mapToInt(Integer::intValue).sum() >= 2);
                before = upgradesOf(leaves);
            }
            awaitTrue("server noticed the exit", Duration.ofSeconds(5), () -> seesPlayers(stays, 1));

            try (BotClient back = new BotClient("bot-2", serverAddress, tokens.get(1), NetworkConditioner.Settings.NONE)) {
                back.start();
                awaitTrue("upgrades are restored", Duration.ofSeconds(5), () ->
                        upgradesOf(back).entrySet().containsAll(before.entrySet()));
                assertThat(back.reliableReceived()).filteredOn(m -> m.type() == ReliableMessageType.PLAYER_JOINED)
                        .extracting(m -> PlayerJoined.decode(m.data()))
                        .anySatisfy(p -> {
                            assertThat(p.clientIndex()).isEqualTo(back.clientIndex());
                            assertThat(p.loadout().hero()).isEqualTo(Hero.KNIGHT);
                            assertThat(p.moveSpeed()).isEqualTo(HeroStats.of(Hero.KNIGHT).moveSpeed());
                        });
            }
        }
    }

    /** Апгрейди гравця так, як їх знає його власний клієнт. */
    private static Map<Integer, Integer> upgradesOf(BotClient bot) {
        Map<Integer, Integer> levels = new HashMap<>();
        for (ReliableMessage m : bot.reliableReceived()) {
            if (m.type() == ReliableMessageType.UPGRADE_APPLIED) {
                UpgradeApplied applied = UpgradeApplied.decode(m.data());
                if (applied.clientIndex() == bot.clientIndex()) {
                    levels.put(applied.upgradeId(), applied.newLevel());
                }
            }
        }
        return levels;
    }

    /** Цілий матч на 12 секунд із хвилями по 4 секунди: від відліку до прощального DISCONNECT. */
    @Test
    void shortMatchRunsToVictoryAndEnds() throws Exception {
        startServer(Map.of(
                "SURVIVORS_MATCH_DURATION_SECONDS", "12",
                "SURVIVORS_MATCH_END_LINGER_SECONDS", "1",
                "SURVIVORS_SPAWNING_WAVE_SECONDS", "4"));
        byte[] token = DevTokens.issueForNewMatch(keys.getPrivate(), 1, "bot").get(0);
        try (BotClient bot = new BotClient("bot", serverAddress, token, BAD_NETWORK)) {
            bot.start();

            awaitTrue("match ends", Duration.ofSeconds(25), () -> bot.matchEnd() != null);
            MatchEnd end = bot.matchEnd();
            assertThat(end.outcome()).isEqualTo(Outcome.VICTORY);
            assertThat(end.wavesReached()).isEqualTo(3);
            assertThat(end.durationMillis()).isEqualTo(12_000);
            assertThat(end.totalEnemiesKilled()).isPositive().isLessThanOrEqualTo(end.totalEnemiesSpawned());
            assertThat(end.players()).singleElement().satisfies(p -> {
                assertThat(p.kills()).isEqualTo(end.totalEnemiesKilled());
                assertThat(p.level()).as("bot collected crystals").isGreaterThan(1);
            });

            List<ReliableMessage> messages = bot.reliableReceived();
            assertThat(messages).filteredOn(m -> m.type() == ReliableMessageType.WAVE_STARTED)
                    .extracting(m -> WaveStarted.decode(m.data()).waveNumber())
                    .containsExactly(1, 2, 3);
            assertThat(messages).filteredOn(m -> m.type() == ReliableMessageType.UPGRADE_APPLIED)
                    .as("bot answered level-up offers").isNotEmpty();
            assertThat(messages).filteredOn(m -> m.type() == ReliableMessageType.MATCH_STATE)
                    .extracting(m -> MatchState.decode(m.data()).phase())
                    .containsExactly(MatchPhase.WAITING_FOR_PLAYERS, MatchPhase.COUNTDOWN, MatchPhase.RUNNING,
                            MatchPhase.ENDED);

            // Після паузи на екран результатів сервер сам прощається.
            awaitTrue("server closes the match", Duration.ofSeconds(10), () -> bot.disconnectReason() != null);
            assertThat(bot.disconnectReason()).isEqualTo(DisconnectReason.MATCH_ENDED);
        }
    }

    @Test
    void tokenSignedWithForeignKeyIsDenied() throws Exception {
        byte[] foreignToken = DevTokens.issueForNewMatch(Ed25519Keys.generate().getPrivate(), 1, "intruder").get(0);
        try (BotClient bot = new BotClient("intruder", serverAddress, foreignToken, NetworkConditioner.Settings.NONE)) {
            bot.start();
            awaitTrue("bot is denied", Duration.ofSeconds(5), () -> bot.state() == BotClient.State.DENIED);
            assertThat(bot.disconnectReason()).isEqualTo(DisconnectReason.INVALID_TOKEN);
        }
    }

    private static boolean seesPlayers(BotClient bot, int count) {
        SnapshotMessage snapshot = bot.lastSnapshot();
        return bot.state() == BotClient.State.CONNECTED && snapshot != null && snapshot.players().size() == count;
    }

    private static MatchPhase phaseOf(BotClient bot) {
        MatchPhase phase = null;
        for (ReliableMessage m : bot.reliableReceived()) {
            if (m.type() == ReliableMessageType.MATCH_STATE) {
                phase = MatchState.decode(m.data()).phase();
            }
        }
        return phase;
    }

    private static SnapshotMessage.PlayerState myState(BotClient bot) {
        return bot.lastSnapshot().players().stream()
                .filter(p -> p.clientIndex() == bot.clientIndex())
                .findFirst()
                .orElseThrow();
    }

    private static void awaitTrue(String what, Duration timeout, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting until " + what);
            }
            Thread.sleep(20);
        }
    }
}
