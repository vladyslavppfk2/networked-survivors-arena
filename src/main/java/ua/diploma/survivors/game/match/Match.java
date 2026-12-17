package ua.diploma.survivors.game.match;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.diploma.survivors.game.ServerConfig.ProjectileReplication;
import ua.diploma.survivors.game.ServerConfig;
import ua.diploma.survivors.game.net.ClientSession;
import ua.diploma.survivors.game.net.ConnectionTable;
import ua.diploma.survivors.game.net.PacketSender;
import ua.diploma.survivors.game.replication.ClientReplicator;
import ua.diploma.survivors.game.sim.GameMap;
import ua.diploma.survivors.game.sim.PlayerEntity;
import ua.diploma.survivors.game.sim.Upgrade;
import ua.diploma.survivors.game.sim.WeaponStats;
import ua.diploma.survivors.game.sim.World;
import ua.diploma.survivors.game.sim.WorldListener;
import ua.diploma.survivors.protocol.PacketType;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.Talents;
import ua.diploma.survivors.protocol.message.GameEvent;
import ua.diploma.survivors.protocol.message.GameplayMessages.ChestOpened;
import ua.diploma.survivors.protocol.message.GameplayMessages.Chests;
import ua.diploma.survivors.protocol.message.GameplayMessages.LevelUpOffer;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;
import ua.diploma.survivors.protocol.message.GameplayMessages.Outcome;
import ua.diploma.survivors.protocol.message.GameplayMessages.UpgradeApplied;
import ua.diploma.survivors.protocol.message.GameplayMessages.UpgradeChoice;
import ua.diploma.survivors.protocol.message.GameplayMessages.WaveStarted;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ConnectAccept;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ReasonMessage;
import ua.diploma.survivors.protocol.message.InputCommand;
import ua.diploma.survivors.protocol.message.InputMessage;
import ua.diploma.survivors.protocol.message.LifecycleMessages.MatchPhase;
import ua.diploma.survivors.protocol.message.LifecycleMessages.MatchState;
import ua.diploma.survivors.protocol.message.LifecycleMessages.PlayerJoined;
import ua.diploma.survivors.protocol.message.LifecycleMessages.PlayerLeft;
import ua.diploma.survivors.protocol.message.PingMessages.Ping;
import ua.diploma.survivors.protocol.message.PingMessages.Pong;
import ua.diploma.survivors.protocol.message.ReliableMessage;
import ua.diploma.survivors.protocol.message.ReliableMessageType;
import ua.diploma.survivors.protocol.message.SnapshotFragments;
import ua.diploma.survivors.protocol.message.SnapshotMessage.EnemyState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PickupState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.PlayerState;
import ua.diploma.survivors.protocol.message.SnapshotMessage.ProjectileState;
import ua.diploma.survivors.protocol.packet.BitWriter;
import ua.diploma.survivors.protocol.packet.DisconnectReason;
import ua.diploma.survivors.protocol.packet.PacketBuilder;
import ua.diploma.survivors.protocol.packet.PacketHeader;
import ua.diploma.survivors.protocol.packet.PacketReader;
import ua.diploma.survivors.protocol.replication.SnapshotFormat;
import ua.diploma.survivors.protocol.replication.WorldView;
import ua.diploma.survivors.protocol.token.ConnectToken;

/**
 * Один матч: власний потік, фіксований тік, гравці, їхні мережеві сесії.
 *
 * <p><b>Правило потоків.</b> Усі поля, крім {@link #inbox} і прапорців зупинки, змінюються лише
 * в потоці матчу. Інші потоки спілкуються з матчем тільки через {@link #post}. Тому в коді нижче
 * немає жодного {@code synchronized} — і не повинно з'явитися.
 *
 * <p><b>Тік</b> (GAME_SERVER.md §3): розібрати вхідні пакети → по одній команді на гравця →
 * симуляція → (кожен N-й тік) снапшоти → надійні повідомлення, таймаути → метрики.
 *
 * <p>Сама гра живе в {@link World}: матч лише передає туди команди гравців і забирає звідти
 * стан і події для снапшотів. Так мережа і правила гри не переплітаються.
 *
 * <p><b>Фази</b> (GAME_SERVER.md §10): очікування гравців → відлік → бій → підсумки.
 * Світ симулюється лише під час бою; в інших фазах тік іде (снапшоти, таймаути, надійний канал
 * працюють), але персонажі стоять.
 */
public final class Match {

    private static final Logger log = LoggerFactory.getLogger(Match.class);

    public static final int MAX_PLAYERS = World.MAX_PLAYERS;
    /** Скільки подій максимум кладемо в один снапшот; решта поїде в наступних. */
    private static final int MAX_EVENTS_PER_SNAPSHOT = 64;
    /** Скільки тіків поспіль можна «доганяти», перш ніж визнати відставання і пропустити час. */
    private static final int MAX_CATCH_UP_TICKS = 5;
    /** Скільки чекати першого гравця і скільки тримати матч порожнім після того, як усі вийшли. */
    private static final long EMPTY_MATCH_TIMEOUT_NANOS = 60_000_000_000L;
    private static final long ABANDONED_MATCH_TIMEOUT_NANOS = 10_000_000_000L;
    private static final int DISCONNECT_REPEATS = 3;

    private final UUID id;
    private final List<UUID> roster;
    private final ServerConfig config;
    private final GameMap map;
    private final PacketSender sender;
    private final ConnectionTable connections;
    private final Consumer<Match> onClosed;
    private final MetricsSink metricsSink;
    private final MatchReporter reporter;
    private final ConcurrentLinkedQueue<MatchEvent> inbox = new ConcurrentLinkedQueue<>();
    private final Thread thread;
    private volatile boolean running = true;
    private volatile boolean closed;

    // ---- далі все належить потоку матчу ----
    private final ClientSession[] sessions = new ClientSession[MAX_PLAYERS];
    private final World world;
    private final InputCommand[] tickCommands = new InputCommand[MAX_PLAYERS];
    private final int[] tickViewTicks = new int[MAX_PLAYERS];
    /** Вид усього світу на поточний снапшот — будується раз на тік і ділиться між клієнтами. */
    private final WorldView worldView = new WorldView(256);
    private final SnapshotFormat snapshotFormat;
    private final PacketBuilder packet = new PacketBuilder();
    /** Сюди кодується снапшот цілком, перш ніж вирішити: один пакет чи кілька фрагментів. */
    private final byte[] snapshotBuffer = new byte[SnapshotFragments.MAX_SNAPSHOT_SIZE];
    private final List<PlayerState> snapshotPlayers = new ArrayList<>();
    private final List<EnemyState> snapshotEnemies = new ArrayList<>();
    private final List<ProjectileState> snapshotProjectiles = new ArrayList<>();
    private final List<PickupState> snapshotPickups = new ArrayList<>();
    private final List<GameEvent> snapshotEvents = new ArrayList<>();
    private boolean snapshotOverflowLogged;
    private final SecureRandom random = new SecureRandom();
    private final long tickNanos;
    private final long timeoutNanos;
    private MatchMetrics metrics;
    private MatchPhase phase = MatchPhase.WAITING_FOR_PLAYERS;
    private int phaseStartTick;
    private boolean anyoneJoined;
    private int firstJoinTick;
    private int lastWaveStartTick;
    /** Підсумок матчу; з'являється разом зі звітом у backend і далі не змінюється. */
    private MatchEnd result;
    /** Підсумки показано і витримано паузу — можна закриватися. */
    private boolean finished;
    private long emptySinceNanos;
    /** Номер пакета, який зараз збирається в {@link #packet} (між beginSequenced і finishSequenced). */
    private int lastSequence;

    Match(UUID id, List<UUID> roster, ServerConfig config, GameMap map, PacketSender sender,
          ConnectionTable connections, MetricsSink metricsSink, MatchReporter reporter, Consumer<Match> onClosed) {
        this.id = id;
        this.roster = List.copyOf(roster);
        this.config = config;
        this.map = map;
        this.sender = sender;
        this.connections = connections;
        this.metricsSink = metricsSink;
        this.reporter = reporter;
        this.onClosed = onClosed;
        this.tickNanos = 1_000_000_000L / config.simulation().tickRate();
        this.timeoutNanos = config.network().connectionTimeoutMs() * 1_000_000L;
        this.world = new World(config.simulation(), map, config.spawning(), config.match(), random.nextLong(),
                new WorldEvents(), config.replication().lagCompensation());
        this.snapshotFormat = ClientReplicator.formatOf(config.replication());
        this.thread = Thread.ofPlatform().name("match-" + id.toString().substring(0, 8)).unstarted(this::run);
    }

    public UUID id() {
        return id;
    }

    void start() {
        thread.start();
    }

    /** Покласти подію в чергу матчу. {@code false} — матч уже закривається, подію ніхто не обробить. */
    public boolean post(MatchEvent event) {
        if (closed) {
            return false;
        }
        inbox.add(event);
        return true;
    }

    /** Зупинити матч ззовні (наприклад, при вимкненні сервера) і дочекатися потоку. */
    public void shutdown() {
        running = false;
        LockSupport.unpark(thread);
        try {
            thread.join(3_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Кількість підключених гравців. Читається з інших потоків лише для /health, тому «приблизно». */
    public int connectedPlayers() {
        int count = 0;
        for (ClientSession s : sessions) {
            if (s != null) {
                count++;
            }
        }
        return count;
    }

    // ------------------------------------------------------------------------------------
    // Ігровий цикл
    // ------------------------------------------------------------------------------------

    private void run() {
        long start = System.nanoTime();
        metrics = new MatchMetrics(id.toString(), metricsSink, start);
        emptySinceNanos = start;
        long nextTick = start;
        DisconnectReason closeReason = DisconnectReason.SERVER_SHUTDOWN;
        try {
            while (running) {
                long now = System.nanoTime();
                if (now < nextTick) {
                    sleepUntil(nextTick);
                    continue;
                }
                // Фіксований крок: якщо ми запізнились (GC, ОС забрала процесор), доганяємо кількома
                // тіками поспіль. Але не безкінечно — інакше після довгої паузи сервер «прокрутив» би
                // сотні тіків за раз і ще більше відстав («спіраль смерті»).
                int caughtUp = 0;
                while (now >= nextTick && caughtUp < MAX_CATCH_UP_TICKS) {
                    runTick();
                    nextTick += tickNanos;
                    caughtUp++;
                    now = System.nanoTime();
                }
                if (now >= nextTick) {
                    long behind = (now - nextTick) / tickNanos + 1;
                    metrics.onTicksDropped(behind);
                    nextTick += behind * tickNanos;
                }
                if (finished || shouldCloseForInactivity(now)) {
                    closeReason = DisconnectReason.MATCH_ENDED;
                    break;
                }
            }
        } catch (RuntimeException e) {
            log.error("Match {} crashed", id, e);
        } finally {
            close(closeReason);
        }
    }

    /**
     * Чекаємо до наступного тіку. На Windows {@code parkNanos} може проспати на 1–2 мс довше
     * замовленого, тому спимо з запасом, а останню мить «докручуємо» в активному очікуванні.
     * Це коштує трохи CPU, зате тіки рівні — а рівність тіків прямо впливає на якість
     * інтерполяції на клієнтах.
     */
    private static void sleepUntil(long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining > 2_000_000L) {
            LockSupport.parkNanos(remaining - 1_500_000L);
        } else if (remaining > 0) {
            Thread.onSpinWait();
        }
    }

    private void runTick() {
        long start = System.nanoTime();
        drainInbox(start);
        simulate();
        advancePhase();
        if (world.tick() % config.simulation().snapshotInterval() == 0) {
            sendSnapshots(start);
        }
        for (ClientSession session : sessions) {
            if (session != null) {
                serviceSession(session, start);
            }
        }
        long end = System.nanoTime();
        metrics.onTick(end - start);
        if (metrics.windowElapsed(end)) {
            flushMetrics(end);
        }
    }

    private void simulate() {
        // Рівно одна команда на гравця за тік — з його буфера (там же згладжується джитер).
        for (int slot = 0; slot < MAX_PLAYERS; slot++) {
            ClientSession session = sessions[slot];
            tickCommands[slot] = session == null ? null : session.inputs.next();
            tickViewTicks[slot] = session == null ? 0 : session.inputs.currentViewTick();
        }
        // Команди з буфера беремо в будь-якій фазі — інакше під час відліку вони накопичились би
        // і після старту гравець «виконав» би все, що натискав, поки чекав.
        if (phase == MatchPhase.RUNNING) {
            world.step(tickCommands, tickViewTicks);
        } else {
            world.idle();
        }
        // Події тіку однакові для всіх — кожен клієнт отримає їх у своїх снапшотах.
        // Події снарядів потрібні лише в режимі projectiles: events — інакше снаряди і так
        // ідуть станом, і події були б зайвим трафіком.
        boolean projectileEvents = config.replication().projectiles() == ProjectileReplication.EVENTS;
        for (GameEvent event : world.events()) {
            if (!projectileEvents && (event instanceof GameEvent.ProjectileSpawned
                    || event instanceof GameEvent.ProjectileDespawned)) {
                continue;
            }
            for (ClientSession session : sessions) {
                if (session != null) {
                    session.events.push(event);
                }
            }
        }
    }

    private boolean shouldCloseForInactivity(long now) {
        if (connectedPlayers() > 0) {
            return false;
        }
        long limit = anyoneJoined ? ABANDONED_MATCH_TIMEOUT_NANOS : EMPTY_MATCH_TIMEOUT_NANOS;
        if (now - emptySinceNanos <= limit) {
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------------------------
    // Фази матчу
    // ------------------------------------------------------------------------------------

    private void advancePhase() {
        int tick = world.tick();
        int rate = config.simulation().tickRate();
        switch (phase) {
            case WAITING_FOR_PLAYERS -> {
                // Чекаємо, поки всі з ростера завантажать сцену. Але не вічно: якщо хтось так і
                // не прийшов, через readyTimeout стартуємо з тими, хто є.
                boolean timedOut = anyoneJoined && connectedPlayers() > 0
                        && tick - firstJoinTick >= config.match().readyTimeoutSeconds() * rate;
                if (allRosterReady() || timedOut) {
                    setPhase(MatchPhase.COUNTDOWN);
                }
            }
            case COUNTDOWN -> {
                if (tick - phaseStartTick >= config.match().countdownSeconds() * rate) {
                    setPhase(MatchPhase.RUNNING);
                }
            }
            case RUNNING -> {
                if (world.isWiped()) {
                    endMatch(Outcome.DEFEAT);
                } else if (world.runningTicks() >= config.match().durationSeconds() * rate) {
                    endMatch(Outcome.VICTORY);
                }
            }
            case ENDED -> {
                // Тримаємо з'єднання ще кілька секунд, щоб MATCH_END точно дійшов надійним каналом.
                if (tick - phaseStartTick >= config.match().endLingerSeconds() * rate) {
                    finished = true;
                }
            }
        }
    }

    private boolean allRosterReady() {
        for (int slot = 0; slot < Math.min(roster.size(), MAX_PLAYERS); slot++) {
            if (sessions[slot] == null || !sessions[slot].ready) {
                return false;
            }
        }
        return true;
    }

    private void setPhase(MatchPhase next) {
        phase = next;
        phaseStartTick = world.tick();
        broadcastReliable(ReliableMessageType.MATCH_STATE, new MatchState(phase, phaseStartTick).encode());
        log.info("Match {}: phase {}", id, phase);
    }

    private void endMatch(Outcome outcome) {
        // Звітуємо одразу, не чекаючи, поки матч закриється: лобі має відкритись для наступної гри.
        report(outcome);
        setPhase(MatchPhase.ENDED);
        broadcastReliable(ReliableMessageType.MATCH_END, result.encode());
        log.info("Match {} ended: {} after {} s, wave {}, {} of {} enemies killed", id, outcome,
                result.durationMillis() / 1000, result.wavesReached(), result.totalEnemiesKilled(),
                result.totalEnemiesSpawned());
    }

    private void report(Outcome outcome) {
        result = world.results(outcome, runningMillis());
        reporter.matchEnded(id, roster, result);
    }

    private long runningMillis() {
        return world.runningTicks() * 1000L / config.simulation().tickRate();
    }

    /** Що зі світу має дійти надійно — перетворюємо на RELIABLE-повідомлення. */
    private final class WorldEvents implements WorldListener {

        @Override
        public void onWaveStarted(int wave) {
            lastWaveStartTick = world.tick();
            broadcastReliable(ReliableMessageType.WAVE_STARTED, new WaveStarted(wave, lastWaveStartTick).encode());
            log.info("Match {}: wave {} started", id, wave);
        }

        @Override
        public void onLevelUpOffer(int clientIndex, int offerId, int[] upgradeIds) {
            ClientSession session = sessions[clientIndex];
            if (session != null) {
                enqueueReliable(session, ReliableMessageType.LEVEL_UP_OFFER, offer(offerId, upgradeIds));
            }
        }

        @Override
        public void onUpgradeApplied(int clientIndex, int upgradeId, int newLevel) {
            broadcastReliable(ReliableMessageType.UPGRADE_APPLIED,
                    new UpgradeApplied(clientIndex, upgradeId, newLevel).encode());
        }

        @Override
        public void onChestsChanged(int mask) {
            broadcastReliable(ReliableMessageType.CHESTS, new Chests(mask).encode());
        }

        @Override
        public void onChestOpened(ChestOpened opened) {
            broadcastReliable(ReliableMessageType.CHEST_OPENED, opened.encode());
        }
    }

    private static byte[] offer(int offerId, int[] upgradeIds) {
        return new LevelUpOffer(offerId, List.of(upgradeIds[0], upgradeIds[1], upgradeIds[2])).encode();
    }

    private void broadcastReliable(int type, byte[] data) {
        for (ClientSession session : sessions) {
            if (session != null) {
                enqueueReliable(session, type, data);
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Вхідні події
    // ------------------------------------------------------------------------------------

    private void drainInbox(long now) {
        MatchEvent event;
        while ((event = inbox.poll()) != null) {
            switch (event) {
                case MatchEvent.JoinRequest join -> onJoinRequest(join.from(), join.token(), now);
                case MatchEvent.IncomingPacket in -> onIncomingPacket(in, now);
            }
        }
    }

    private void onJoinRequest(InetSocketAddress from, ConnectToken token, long now) {
        ClientSession existing = findByAddress(from);
        if (existing != null) {
            // Клієнт не отримав CONNECT_ACCEPT і повторив handshake — просто відповідаємо ще раз.
            sendConnectAccept(existing);
            return;
        }
        int slot = roster.indexOf(token.userId());
        if (slot < 0 || slot >= MAX_PLAYERS) {
            // Токен валідний, але roster у ньому не збігається з тим, з яким матч створили.
            sendHandshakeReason(from, PacketType.CONNECT_DENY, DisconnectReason.NOT_IN_ROSTER);
            connections.remove(from, this);
            return;
        }

        ClientSession previous = sessions[slot];
        if (previous != null) {
            // Той самий гравець зайшов з нової адреси (змінилась мережа, перезапустив гру).
            // Стара сесія вже не жива — тихо прибираємо її, персонаж лишається на місці.
            log.info("Match {}: player {} reconnected from {}", id, slot, from);
            connections.remove(previous.address, this);
        }

        ClientSession session = new ClientSession(from, slot, newSessionKey(), token.userId(), token.displayName(), now);
        session.replicator = new ClientReplicator(config.replication(), config.simulation().enemyCapacity(),
                config.simulation().projectileCapacity(), config.simulation().pickupCapacity());
        sessions[slot] = session;
        PlayerEntity player = world.addPlayer(slot, token.loadout(), spawnX(slot), spawnY(slot));
        if (!anyoneJoined) {
            anyoneJoined = true;
            firstJoinTick = world.tick();
            reporter.matchStarted(id);
        }
        sendConnectAccept(session);

        // Новенькому (або тому, хто перепідключився) розповідаємо все, що він мав би вже знати.
        enqueueReliable(session, ReliableMessageType.MATCH_STATE, new MatchState(phase, phaseStartTick).encode());
        introduce(session, session);
        if (world.wave() > 0) {
            enqueueReliable(session, ReliableMessageType.WAVE_STARTED,
                    new WaveStarted(world.wave(), lastWaveStartTick).encode());
        }
        if (world.chestMask() != 0) {
            enqueueReliable(session, ReliableMessageType.CHESTS, new Chests(world.chestMask()).encode());
        }
        if (player.offerId != 0) {
            enqueueReliable(session, ReliableMessageType.LEVEL_UP_OFFER, offer(player.offerId, player.offer));
        }
        if (result != null) {
            enqueueReliable(session, ReliableMessageType.MATCH_END, result.encode());
        }
        for (ClientSession other : sessions) {
            if (other != null && other != session) {
                introduce(other, session);
                introduce(session, other);
            }
        }
        log.info("Match {}: player {} '{}' ({}) joined from {}", id, slot, token.displayName(), player.hero, from);
    }

    /**
     * Розповідає {@code to} про гравця {@code who}: ім'я, герой і вже взяті апгрейди. Апгрейди
     * потрібні тим, хто зайшов посеред матчу: від них залежить власна швидкість (prediction)
     * і те, чи малювати ауру товариша.
     */
    private void introduce(ClientSession who, ClientSession to) {
        PlayerEntity player = world.player(who.clientIndex);
        WeaponStats weapon = player.weaponStats(player.stats.weapon());
        enqueueReliable(to, ReliableMessageType.PLAYER_JOINED,
                new PlayerJoined(who.clientIndex, player.loadout, player.baseMoveSpeed(),
                        weapon.cooldownSeconds() * (1 - player.talent(Talents.Effect.COOLDOWN)),
                        weapon.reach(), weapon.halfArc(), who.displayName).encode());
        for (Upgrade upgrade : Upgrade.values()) {
            int level = player.upgradeLevel(upgrade);
            if (level > 0) {
                enqueueReliable(to, ReliableMessageType.UPGRADE_APPLIED,
                        new UpgradeApplied(who.clientIndex, upgrade.id, level).encode());
            }
        }
    }

    private void onIncomingPacket(MatchEvent.IncomingPacket in, long now) {
        ClientSession session = findByAddress(in.from());
        if (session == null) {
            return; // гравець щойно відключився, а пакет ще був у черзі
        }
        PacketHeader header = in.header();
        if (header.sessionKey() != session.sessionKey) {
            metrics.onPacketRejected();
            return;
        }
        if (!session.received.onReceived(header.sequence())) {
            return; // дублікат або дуже старий пакет
        }
        session.lastReceivedNanos = in.receivedAtNanos();
        metrics.onPacketIn(in.data().length);
        // Підтвердження в заголовку обробляємо для будь-якого типу пакета — для того вони там і є.
        session.sentLog.processAcks(header.ack(), header.ackBits(), now, session.reliable::onPacketAcked);

        byte[] data = in.data();
        try {
            switch (header.type()) {
                case INPUT -> onInput(session, InputMessage.read(PacketReader.payloadBits(data, data.length)));
                case PING -> onPing(session, Ping.read(PacketReader.payload(data, data.length)), in.receivedAtNanos(), now);
                case RELIABLE -> session.reliable.receive(
                        ReliableMessage.readPacket(PacketReader.payload(data, data.length)),
                        message -> onReliableMessage(session, message));
                case DISCONNECT -> disconnect(session, DisconnectReason.CLIENT_QUIT, false, now);
                default -> {
                    // PONG поки не використовуємо: сервер сам не пінгує, RTT рахує з підтверджень.
                }
            }
        } catch (ProtocolException | IllegalArgumentException e) {
            metrics.onPacketRejected();
        }
    }

    private void onInput(ClientSession session, InputMessage input) {
        session.lastSnapshotTickAcked = Math.max(session.lastSnapshotTickAcked, input.lastSnapshotTick());
        session.events.acknowledge(session.lastSnapshotTickAcked);
        for (int i = 0; i < input.commands().size(); i++) {
            InputCommand command = input.commands().get(i);
            // Кожна команда знає, на скільки тіків раніше за «найновіший» клієнт бачив світ.
            int viewTick = input.newestViewTick() - command.viewTickOffset();
            session.inputs.add(input.firstCommandSeq() + i, command, viewTick);
        }
    }

    private void onPing(ClientSession session, Ping ping, long receivedAtNanos, long now) {
        int processingMicros = (int) Math.min(Integer.MAX_VALUE, (now - receivedAtNanos) / 1_000);
        ByteBuffer buf = beginSequenced(session, PacketType.PONG);
        new Pong(ping.pingId(), ping.senderTimeMicros(), world.tick(), processingMicros).write(buf);
        finishSequenced(session, now);
    }

    private void onReliableMessage(ClientSession session, ReliableMessage message) {
        switch (message.type()) {
            case ReliableMessageType.CLIENT_READY -> {
                session.ready = true;
                log.debug("Match {}: player {} is ready", id, session.clientIndex);
            }
            case ReliableMessageType.UPGRADE_CHOICE -> {
                UpgradeChoice choice = UpgradeChoice.decode(message.data());
                if (!world.chooseUpgrade(session.clientIndex, choice.offerId(), choice.choiceIndex())) {
                    log.debug("Match {}: player {} sent stale or invalid upgrade choice {}", id,
                            session.clientIndex, choice);
                }
            }
            default -> log.debug("Match {}: ignoring reliable message type {} from player {}",
                    id, message.type(), session.clientIndex);
        }
    }

    // ------------------------------------------------------------------------------------
    // Вихідні пакети
    // ------------------------------------------------------------------------------------

    private void sendSnapshots(long now) {
        // Стан світу однаковий для всіх, тож збираємо і квантуємо його один раз. Далі кожен
        // клієнт отримує свою версію: від свого baseline, зі своєю зоною інтересу і подіями.
        snapshotPlayers.clear();
        snapshotEnemies.clear();
        snapshotProjectiles.clear();
        snapshotPickups.clear();
        world.collectState(snapshotPlayers, snapshotEnemies, snapshotProjectiles, snapshotPickups);
        worldView.fill(snapshotFormat, snapshotEnemies, snapshotProjectiles, snapshotPickups);
        int tick = world.tick();

        for (ClientSession session : sessions) {
            if (session == null) {
                continue;
            }
            snapshotEvents.clear();
            int eventFrom = session.events.collect(tick, snapshotEvents, MAX_EVENTS_PER_SNAPSHOT);
            int length;
            try {
                BitWriter bits = new BitWriter(snapshotBuffer, 0, snapshotBuffer.length);
                session.replicator.write(bits, tick, session.inputs.lastProcessed(), session.lastSnapshotTickAcked,
                        worldView, snapshotPlayers, session.clientIndex, snapshotEvents, eventFrom);
                length = bits.flush();
            } catch (ProtocolException tooBig) {
                // Світ не влазить навіть у 64 фрагменти. Для режиму full це межа протоколу —
                // треба менше ворогів або delta-режим. Не падаємо, просто пропускаємо снапшот.
                if (!snapshotOverflowLogged) {
                    log.warn("Match {}: snapshot with {} enemies exceeds {} bytes, skipping",
                            id, snapshotEnemies.size(), SnapshotFragments.MAX_SNAPSHOT_SIZE);
                    snapshotOverflowLogged = true;
                }
                return;
            }
            sendSnapshot(session, tick, length, now);
        }
    }

    /** Невеликий снапшот іде одним пакетом SNAPSHOT, великий — кількома SNAPSHOT_FRAGMENT. */
    private void sendSnapshot(ClientSession session, int tick, int length, long now) {
        if (length <= ProtocolConstants.MAX_PAYLOAD_SIZE) {
            beginSequenced(session, PacketType.SNAPSHOT).put(snapshotBuffer, 0, length);
            finishSequenced(session, now);
            metrics.onSnapshot(length, 1);
            return;
        }
        int fragments = SnapshotFragments.fragmentCount(length);
        for (int index = 0; index < fragments; index++) {
            ByteBuffer buf = beginSequenced(session, PacketType.SNAPSHOT_FRAGMENT);
            SnapshotFragments.writeFragment(buf, tick, snapshotBuffer, length, index);
            finishSequenced(session, now);
        }
        metrics.onSnapshot(length, fragments);
    }

    /** Повтори надійних повідомлень, таймаут, облік втрат — усе, що робимо з сесією кожен тік. */
    private void serviceSession(ClientSession session, long now) {
        if (now - session.lastReceivedNanos > timeoutNanos) {
            log.info("Match {}: player {} timed out", id, session.clientIndex);
            disconnect(session, DisconnectReason.TIMEOUT, false, now);
            return;
        }
        List<ReliableMessage> due = session.reliable.collectDue(
                now, session.rttMillisOrDefault(), ProtocolConstants.MAX_PAYLOAD_SIZE);
        if (!due.isEmpty()) {
            ByteBuffer buf = beginSequenced(session, PacketType.RELIABLE);
            int sequence = lastSequence;
            ReliableMessage.writePacket(buf, due);
            finishSequenced(session, now);
            // Запам'ятовуємо, які повідомлення поїхали цим пакетом: коли його підтвердять,
            // вони вважатимуться доставленими.
            session.reliable.onPacketSent(sequence, due);
        }
    }

    private void enqueueReliable(ClientSession session, int type, byte[] data) {
        try {
            session.reliable.enqueue(type, data);
        } catch (IllegalStateException windowFull) {
            // 256 непідтверджених повідомлень — клієнт фактично не відповідає вже давно.
            disconnect(session, DisconnectReason.TIMEOUT, false, System.nanoTime());
        }
    }

    /**
     * Починає пакет з номером у межах сесії: бере наступний sequence і проставляє в заголовок
     * наші підтвердження. Після запису payload — обов'язково {@link #finishSequenced}.
     */
    private ByteBuffer beginSequenced(ClientSession session, PacketType type) {
        lastSequence = session.sentLog.nextSequence();
        return packet.begin(header(session, type, lastSequence));
    }

    private PacketHeader header(ClientSession session, PacketType type, int sequence) {
        return new PacketHeader(type, session.sessionKey, sequence, session.received.ack(), session.received.ackBits());
    }

    private void finishSequenced(ClientSession session, long now) {
        int length = packet.seal();
        session.sentLog.onSent(lastSequence, now);
        sender.send(packet.array(), length, session.address);
        metrics.onPacketOut(length);
    }

    private void sendConnectAccept(ClientSession session) {
        ConnectAccept accept = new ConnectAccept(
                session.sessionKey,
                session.clientIndex,
                world.player(session.clientIndex).entityId,
                config.simulation().tickRate(),
                config.simulation().snapshotInterval(),
                world.tick(),
                config.replication().flags(),
                map.halfSize,
                map.hash(),
                map.name);
        accept.write(packet.begin(PacketType.CONNECT_ACCEPT));
        sender.send(packet.array(), packet.seal(), session.address);
    }

    private void sendHandshakeReason(InetSocketAddress to, PacketType type, DisconnectReason reason) {
        new ReasonMessage(reason).write(packet.begin(type));
        sender.send(packet.array(), packet.seal(), to);
    }

    // ------------------------------------------------------------------------------------
    // Відключення і закриття
    // ------------------------------------------------------------------------------------

    /**
     * @param notifyClient чи слати гравцю DISCONNECT. Не шлемо, якщо він сам пішов або зник.
     */
    private void disconnect(ClientSession session, DisconnectReason reason, boolean notifyClient, long now) {
        if (sessions[session.clientIndex] != session) {
            return;
        }
        if (notifyClient) {
            // DISCONNECT ненадійний, тому шлемо кілька разів — хоч один та дійде.
            for (int i = 0; i < DISCONNECT_REPEATS; i++) {
                new ReasonMessage(reason).write(beginSequenced(session, PacketType.DISCONNECT));
                finishSequenced(session, now);
            }
        }
        sessions[session.clientIndex] = null;
        world.removePlayer(session.clientIndex);
        connections.remove(session.address, this);
        for (ClientSession other : sessions) {
            if (other != null) {
                enqueueReliable(other, ReliableMessageType.PLAYER_LEFT, new PlayerLeft(session.clientIndex, reason).encode());
            }
        }
        if (connectedPlayers() == 0) {
            emptySinceNanos = now;
        }
        log.info("Match {}: player {} left ({})", id, session.clientIndex, reason);
    }

    private void close(DisconnectReason reason) {
        closed = true;
        if (result == null && anyoneJoined) {
            // Усі пішли, сервер вимикають або матч впав. Гравцям казати вже нічого,
            // але backend має знати, що матч не триватиме вічно.
            report(Outcome.ABORTED);
            log.info("Match {} aborted", id);
        }
        long now = System.nanoTime();
        for (ClientSession session : sessions) {
            if (session != null) {
                disconnect(session, reason, true, now);
            }
        }
        // Пакети, що прийшли вже після закриття, нікому не потрібні, але таблицю адрес чистимо.
        MatchEvent leftover;
        while ((leftover = inbox.poll()) != null) {
            if (leftover instanceof MatchEvent.JoinRequest join) {
                connections.remove(join.from(), this);
            }
        }
        onClosed.accept(this);
    }

    private void flushMetrics(long now) {
        int clients = 0;
        double rttSum = 0;
        int rttCount = 0;
        long sent = 0;
        long lost = 0;
        for (ClientSession s : sessions) {
            if (s == null) {
                continue;
            }
            clients++;
            s.sentLog.sweepLost(now);
            if (s.sentLog.rtt().hasSample()) {
                rttSum += s.sentLog.rtt().rttMillis();
                rttCount++;
            }
            sent += s.sentLog.sent();
            lost += s.sentLog.lost();
        }
        metrics.flush(now, clients, rttCount == 0 ? 0 : rttSum / rttCount, sent == 0 ? 0 : 100.0 * lost / sent,
                world.enemies().count(), world.projectiles().count());
    }

    // ------------------------------------------------------------------------------------

    private ClientSession findByAddress(InetSocketAddress address) {
        for (ClientSession s : sessions) {
            if (s != null && s.address.equals(address)) {
                return s;
            }
        }
        return null;
    }

    private int newSessionKey() {
        int key;
        do {
            key = random.nextInt();
        } while (key == 0); // 0 означає «сесії немає» в заголовках handshake
        return key;
    }

    /** Гравці з'являються по кутах невеликого квадрата навколо центру арени. */
    private static float spawnX(int slot) {
        return (slot % 2 == 0) ? -2f : 2f;
    }

    private static float spawnY(int slot) {
        return (slot < 2) ? -2f : 2f;
    }
}
