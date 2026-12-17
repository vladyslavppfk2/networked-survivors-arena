package ua.diploma.survivors.bots;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;
import ua.diploma.survivors.protocol.PacketType;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.ProtocolException;
import ua.diploma.survivors.protocol.message.GameEvent;
import ua.diploma.survivors.protocol.message.GameplayMessages.LevelUpOffer;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;
import ua.diploma.survivors.protocol.message.GameplayMessages.UpgradeChoice;
import ua.diploma.survivors.protocol.message.HandshakeMessages.Challenge;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ChallengeResponse;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ConnectAccept;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ConnectRequest;
import ua.diploma.survivors.protocol.message.HandshakeMessages.ReasonMessage;
import ua.diploma.survivors.protocol.message.InputCommand;
import ua.diploma.survivors.protocol.message.InputMessage;
import ua.diploma.survivors.protocol.message.PingMessages.Ping;
import ua.diploma.survivors.protocol.message.PingMessages.Pong;
import ua.diploma.survivors.protocol.message.ReliableMessage;
import ua.diploma.survivors.protocol.message.ReliableMessageType;
import ua.diploma.survivors.protocol.message.SnapshotFragments;
import ua.diploma.survivors.protocol.message.SnapshotMessage;
import ua.diploma.survivors.protocol.packet.BitReader;
import ua.diploma.survivors.protocol.packet.BitWriter;
import ua.diploma.survivors.protocol.packet.DisconnectReason;
import ua.diploma.survivors.protocol.packet.PacketBuilder;
import ua.diploma.survivors.protocol.packet.PacketHeader;
import ua.diploma.survivors.protocol.packet.PacketReader;
import ua.diploma.survivors.protocol.packet.SequenceNumbers;
import ua.diploma.survivors.protocol.replication.SnapshotDecoder;
import ua.diploma.survivors.protocol.replication.SnapshotFormat;
import ua.diploma.survivors.protocol.transport.NetworkConditioner;
import ua.diploma.survivors.protocol.transport.ReceivedPacketTracker;
import ua.diploma.survivors.protocol.transport.ReliableChannel;
import ua.diploma.survivors.protocol.transport.RttEstimator;
import ua.diploma.survivors.protocol.transport.SentPacketLog;

/**
 * Headless-клієнт: підключається до сервера тим самим протоколом, що й Unity,
 * і «грає» за скриптом: ходить по колу, збирає кристали поблизу, стріляє в найближчого ворога
 * і на кожному рівні бере апгрейд.
 *
 * <p>Навіщо: перевіряти сервер без Unity, навантажувати його десятками «гравців»
 * і проводити відтворювані експерименти (ADR-011). Prediction та інтерполяції тут поки немає —
 * бот лише рахує, що отримав, і міряє RTT.
 *
 * <p>Усе відбувається в одному потоці бота. Пакети з сокета проходять через емулятор мережі
 * і потрапляють у чергу {@link #inbound}, звідки цикл бота їх розбирає на початку кожного тіку.
 */
public final class BotClient implements AutoCloseable {

    public enum State { CONNECTING, CONNECTED, DENIED, DISCONNECTED, TIMED_OUT }

    private static final long HANDSHAKE_RESEND_NANOS = 250_000_000L;
    private static final long HANDSHAKE_TIMEOUT_NANOS = 10_000_000_000L;
    private static final long PING_INTERVAL_NANOS = 500_000_000L;
    private static final long SERVER_TIMEOUT_NANOS = 5_000_000_000L;
    /** Трохи менше за дальність базової стріли (18 м/с × 1,2 с). */
    private static final double FIRE_RANGE = 20;
    private static final double PICKUP_SEARCH_RADIUS = 15;

    private final String name;
    private final InetSocketAddress server;
    private final byte[] connectToken;
    private final DatagramChannel channel;
    private final NetworkConditioner inboundNet;
    private final NetworkConditioner outboundNet;
    private final ConcurrentLinkedQueue<byte[]> inbound = new ConcurrentLinkedQueue<>();
    private final Thread thread;
    private volatile boolean running = true;

    // ---- далі все належить потоку бота (окрім volatile-полів статистики) ----
    private final PacketBuilder packet = new PacketBuilder();
    private final ReceivedPacketTracker received = new ReceivedPacketTracker();
    private final SentPacketLog sentLog = new SentPacketLog();
    private final ReliableChannel reliable = new ReliableChannel();
    private final RttEstimator pingRtt = new RttEstimator();
    private final SnapshotFragments.Assembler fragments = new SnapshotFragments.Assembler();
    /** Номер наступної події, яку ми ще не бачили (події повторюються в кількох снапшотах). */
    private int nextEventSeq;
    /** Останні команди за номером (кільце). Більше 64 непідтверджених бути не може. */
    private final InputCommand[] commandHistory = new InputCommand[64];
    /** Тік світу, який бот «бачив», коли створював команду, — для lag compensation на сервері. */
    private final int[] commandViewTicks = new int[64];
    private volatile SnapshotDecoder decoder;
    /** Снаряди, про які бот знає з подій PROJECTILE_SPAWN (режим projectiles: events). */
    private final java.util.Set<Integer> trackedProjectiles = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile long projectileSpawnEvents;
    private volatile State state = State.CONNECTING;
    private volatile DisconnectReason disconnectReason;
    private byte[] cookie;
    private int sessionKey;
    private int tickRate = 30;
    private int nextCommandSeq = 1;
    private int firstUnackedCommandSeq = 1;
    private int lastSnapshotTick;
    private int pingId;
    /** Номер пакета, який зараз збирається (між beginSequenced і finishSequenced). */
    private int currentSequence;
    private long lastHandshakeSendNanos = Long.MIN_VALUE;
    private long lastPingNanos;
    private long lastHeardNanos;
    private final long startedNanos = System.nanoTime();

    // ---- статистика, яку читає головний потік ----
    private volatile int clientIndex = -1;
    private volatile SnapshotMessage lastSnapshot;
    private volatile long snapshotsReceived;
    private volatile int kills;
    private volatile int timesDowned;
    private volatile long eventsReceived;
    private volatile long bytesReceived;
    private volatile long bytesSent;
    private final List<ReliableMessage> reliableReceived = new CopyOnWriteArrayList<>();
    private volatile MatchEnd matchEnd;
    private volatile int upgradesChosen;
    private volatile Probe probe;

    /**
     * Спостерігач для експериментів: бачить кожен прийнятий снапшот і кожен тік бота.
     * Викликається з потоку бота.
     */
    public interface Probe {
        void onSnapshot(long nanos, SnapshotMessage snapshot);

        void onFrame(long nanos);
    }

    /** Ставити до {@link #start()}. */
    public void probe(Probe probe) {
        this.probe = probe;
    }

    public BotClient(String name, InetSocketAddress server, byte[] connectToken, NetworkConditioner.Settings network)
            throws IOException {
        this.name = name;
        this.server = server;
        this.connectToken = connectToken;
        this.channel = DatagramChannel.open();
        channel.configureBlocking(false);
        channel.bind(new InetSocketAddress(server.getAddress().isLoopbackAddress() ? "127.0.0.1" : "0.0.0.0", 0));
        this.inboundNet = new NetworkConditioner(network, name + "-net-in");
        this.outboundNet = new NetworkConditioner(
                new NetworkConditioner.Settings(network.latencyMillis(), network.jitterMillis(),
                        network.lossPercent(), network.duplicatePercent(), network.seed() + 7),
                name + "-net-out");
        this.thread = Thread.ofPlatform().name(name).daemon(true).unstarted(this::run);
    }

    public void start() {
        thread.start();
    }

    private void run() {
        long tickNanos = 1_000_000_000L / tickRate;
        long nextTick = System.nanoTime();
        byte[] receiveBuffer = new byte[ProtocolConstants.MAX_PACKET_SIZE + 1];
        while (running) {
            readSocket(receiveBuffer);
            long now = System.nanoTime();
            // Пакети розбираємо щоітерації (~1 мс), а не раз на тік: так час приходу снапшота
            // точний, як у клієнта з високим FPS. Це важливо для вимірювань інтерполяції.
            processInbound(now);
            if (now < nextTick) {
                LockSupport.parkNanos(Math.min(nextTick - now, 1_000_000L));
                continue;
            }
            nextTick += tickNanos;
            if (now - nextTick > 5 * tickNanos) {
                nextTick = now; // бот відстав (наприклад, машина перевантажена) — не доганяємо
            }
            switch (state) {
                case CONNECTING -> handshakeStep(now);
                case CONNECTED -> playStep(now);
                default -> running = false;
            }
        }
        if (state == State.CONNECTED) {
            sendDisconnect();
            state = State.DISCONNECTED;
        }
    }

    // ------------------------------------------------------------------------------------
    // Мережа
    // ------------------------------------------------------------------------------------

    private void readSocket(byte[] buffer) {
        ByteBuffer wrapped = ByteBuffer.wrap(buffer);
        try {
            while (true) {
                wrapped.clear();
                SocketAddress from = channel.receive(wrapped);
                if (from == null) {
                    return;
                }
                if (!from.equals(server)) {
                    continue; // чужі пакети ігноруємо
                }
                inboundNet.process(buffer, 0, wrapped.position(),
                        (d, off, len) -> inbound.add(java.util.Arrays.copyOfRange(d, off, off + len)));
            }
        } catch (IOException e) {
            // На Windows після закриття сервера сюди приходить "port unreachable" — не страшно.
        }
    }

    private void send(int length) {
        bytesSent += length;
        outboundNet.process(packet.array(), 0, length, (d, off, len) -> {
            try {
                channel.send(ByteBuffer.wrap(d, off, len), server);
            } catch (IOException ignored) {
                // UDP: не відправилось — значить, загубилось.
            }
        });
    }

    private void processInbound(long now) {
        byte[] data;
        while ((data = inbound.poll()) != null) {
            bytesReceived += data.length;
            try {
                handlePacket(data, now);
            } catch (ProtocolException | IllegalArgumentException e) {
                // зламаний пакет — пропускаємо
            }
        }
        if (state == State.CONNECTED && now - lastHeardNanos > SERVER_TIMEOUT_NANOS) {
            state = State.TIMED_OUT;
        }
    }

    private void handlePacket(byte[] data, long now) {
        PacketHeader header = PacketReader.readHeader(data, data.length);
        switch (header.type()) {
            case CHALLENGE -> {
                if (state == State.CONNECTING) {
                    cookie = Challenge.read(PacketReader.payload(data, data.length)).cookie();
                    lastHandshakeSendNanos = Long.MIN_VALUE; // відповідаємо одразу
                }
                return;
            }
            case CONNECT_ACCEPT -> {
                if (state == State.CONNECTING) {
                    ConnectAccept accept = ConnectAccept.read(PacketReader.payload(data, data.length));
                    sessionKey = accept.sessionKey();
                    clientIndex = accept.clientIndex();
                    tickRate = accept.tickRate();
                    // Як розбирати снапшоти, сервер каже один раз — прапорцями в CONNECT_ACCEPT.
                    decoder = new SnapshotDecoder(SnapshotFormat.fromFlags(accept.replicationFlags()));
                    state = State.CONNECTED;
                    lastHeardNanos = now;
                    reliable.enqueue(ReliableMessageType.CLIENT_READY, new byte[0]);
                }
                return;
            }
            case CONNECT_DENY -> {
                disconnectReason = ReasonMessage.read(PacketReader.payload(data, data.length)).reason();
                state = State.DENIED;
                return;
            }
            default -> {
            }
        }

        // Далі — лише пакети встановленої сесії.
        if (state != State.CONNECTED || header.sessionKey() != sessionKey || !received.onReceived(header.sequence())) {
            return;
        }
        lastHeardNanos = now;
        sentLog.processAcks(header.ack(), header.ackBits(), now, reliable::onPacketAcked);
        switch (header.type()) {
            case SNAPSHOT -> onSnapshot(decoder.decode(PacketReader.payloadBits(data, data.length)));
            case SNAPSHOT_FRAGMENT -> {
                int length = fragments.accept(PacketReader.payload(data, data.length));
                if (length >= 0) {
                    onSnapshot(decoder.decode(new BitReader(fragments.buffer(), 0, length)));
                }
            }
            case PONG -> {
                Pong pong = Pong.read(PacketReader.payload(data, data.length));
                double rtt = (nowMicros() - pong.echoTimeMicros() - pong.processingMicros()) / 1000.0;
                pingRtt.addSample(rtt);
            }
            case RELIABLE -> reliable.receive(
                    ReliableMessage.readPacket(PacketReader.payload(data, data.length)), this::onReliable);
            case DISCONNECT -> {
                disconnectReason = ReasonMessage.read(PacketReader.payload(data, data.length)).reason();
                state = State.DISCONNECTED;
            }
            default -> {
            }
        }
    }

    private void onSnapshot(SnapshotMessage snapshot) {
        // null — delta-снапшот від baseline, якого в нас немає. Пропускаємо: сервер помітить,
        // що ми нічого нового не підтверджуємо, і закодує від того, що в нас є.
        // Снапшоти можуть прийти не по порядку — старіший за вже отриманий теж ігноруємо.
        if (snapshot == null || snapshot.serverTick() <= lastSnapshotTick) {
            return;
        }
        lastSnapshotTick = snapshot.serverTick();
        lastSnapshot = snapshot;
        snapshotsReceived++;
        Probe p = probe;
        if (p != null) {
            p.onSnapshot(System.nanoTime(), snapshot);
        }
        // Сервер підтвердив команди до lastProcessedInput — їх більше не треба повторювати в INPUT.
        firstUnackedCommandSeq = Math.max(firstUnackedCommandSeq, snapshot.lastProcessedInput() + 1);

        // Ті самі події приходять у кількох снапшотах поспіль — обробляємо кожну один раз.
        for (int k = 0; k < snapshot.events().size(); k++) {
            int seq = (snapshot.eventFrom() + k) & SequenceNumbers.MASK;
            if (seq != nextEventSeq && !SequenceNumbers.isNewer(seq, nextEventSeq)) {
                continue;
            }
            nextEventSeq = SequenceNumbers.next(seq);
            onEvent(snapshot.events().get(k));
        }
    }

    private void onReliable(ReliableMessage message) {
        reliableReceived.add(message);
        switch (message.type()) {
            case ReliableMessageType.LEVEL_UP_OFFER -> {
                // Справжній гравець думав би; бот бере варіант «по колу», щоб апгрейди були різні.
                LevelUpOffer offer = LevelUpOffer.decode(message.data());
                int choice = upgradesChosen % offer.upgradeIds().size();
                reliable.enqueue(ReliableMessageType.UPGRADE_CHOICE, new UpgradeChoice(offer.offerId(), choice).encode());
                upgradesChosen++;
            }
            case ReliableMessageType.MATCH_END -> matchEnd = MatchEnd.decode(message.data());
            default -> {
            }
        }
    }

    private void onEvent(GameEvent event) {
        eventsReceived++;
        switch (event) {
            case GameEvent.EnemyKilled killed when killed.killerIndex() == clientIndex -> kills++;
            case GameEvent.PlayerDowned downed when downed.clientIndex() == clientIndex -> timesDowned++;
            case GameEvent.ProjectileSpawned spawned -> {
                projectileSpawnEvents++;
                trackedProjectiles.add(spawned.slot());
            }
            case GameEvent.ProjectileDespawned despawned -> trackedProjectiles.remove(despawned.slot());
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Поведінка
    // ------------------------------------------------------------------------------------

    private void handshakeStep(long now) {
        if (now - startedNanos > HANDSHAKE_TIMEOUT_NANOS) {
            state = State.TIMED_OUT;
            return;
        }
        if (lastHandshakeSendNanos != Long.MIN_VALUE && now - lastHandshakeSendNanos < HANDSHAKE_RESEND_NANOS) {
            return;
        }
        lastHandshakeSendNanos = now;
        if (cookie == null) {
            new ConnectRequest(connectToken).write(packet.begin(PacketType.CONNECT_REQUEST));
        } else {
            new ChallengeResponse(cookie, connectToken).write(packet.begin(PacketType.CHALLENGE_RESPONSE));
        }
        send(packet.seal());
    }

    private void playStep(long now) {
        Probe p = probe;
        if (p != null) {
            p.onFrame(now);
        }
        // Скрипт: повільно ходимо по колу, щоб позиція постійно змінювалась. Якщо поруч лежить
        // кристал — спершу йдемо по нього, інакше бот ніколи не отримав би рівня.
        double t = (now - startedNanos) / 1e9;
        double angle = t * 0.8 + (clientIndex * Math.PI / 2);
        double[] crystal = nearestPickup();
        if (crystal != null) {
            angle = Math.atan2(crystal[1], crystal[0]);
        }
        double aim = angle;
        int buttons = 0;
        double[] target = nearestEnemy();
        if (target != null) {
            // Цілимось туди, де ворог був у останньому снапшоті. Без інтерполяції і поправки на
            // затримку бот трохи маже — але вороги повільні й великі, тож влучає часто.
            aim = Math.atan2(target[1], target[0]);
            buttons = InputCommand.FIRE;
        }
        InputCommand command = new InputCommand(
                (int) Math.round(Math.cos(angle) * 127),
                (int) Math.round(Math.sin(angle) * 127),
                toAimSteps(aim),
                buttons,
                0);
        commandHistory[nextCommandSeq % commandHistory.length] = command;
        // Бот не інтерполює і «бачить» рівно останній отриманий снапшот.
        commandViewTicks[nextCommandSeq % commandViewTicks.length] = lastSnapshotTick;
        nextCommandSeq++;
        sendInput();

        if (now - lastPingNanos >= PING_INTERVAL_NANOS) {
            lastPingNanos = now;
            new Ping(pingId++ & 0xFFFF, nowMicros()).write(beginSequenced(PacketType.PING));
            finishSequenced(now);
        }

        List<ReliableMessage> due = reliable.collectDue(now, rttOrDefault(), ProtocolConstants.MAX_PAYLOAD_SIZE);
        if (!due.isEmpty()) {
            ByteBuffer buf = beginSequenced(PacketType.RELIABLE);
            int sequence = currentSequence;
            ReliableMessage.writePacket(buf, due);
            finishSequenced(now);
            reliable.onPacketSent(sequence, due);
        }
    }

    /** Вектор від нашого гравця до найближчого кристала в радіусі 15 м, або null. */
    private double[] nearestPickup() {
        SnapshotMessage snapshot = lastSnapshot;
        SnapshotMessage.PlayerState me = me(snapshot);
        if (me == null) {
            return null;
        }
        double[] best = null;
        double bestDistance = PICKUP_SEARCH_RADIUS * PICKUP_SEARCH_RADIUS;
        for (SnapshotMessage.PickupState p : snapshot.pickups()) {
            double dx = p.posX() - me.posX();
            double dy = p.posY() - me.posY();
            double d2 = dx * dx + dy * dy;
            if (d2 < bestDistance) {
                bestDistance = d2;
                best = new double[]{dx, dy};
            }
        }
        return best;
    }

    /** Наш живий персонаж в останньому снапшоті, або null. */
    private SnapshotMessage.PlayerState me(SnapshotMessage snapshot) {
        if (snapshot == null) {
            return null;
        }
        for (SnapshotMessage.PlayerState p : snapshot.players()) {
            if (p.clientIndex() == clientIndex && p.state() == SnapshotMessage.PlayerState.STATE_ALIVE) {
                return p;
            }
        }
        return null;
    }

    /** Вектор від нашого гравця до найближчого ворога в межах дальності пострілу, або null. */
    private double[] nearestEnemy() {
        SnapshotMessage snapshot = lastSnapshot;
        SnapshotMessage.PlayerState me = me(snapshot);
        if (me == null) {
            return null;
        }
        double[] best = null;
        double bestDistance = FIRE_RANGE * FIRE_RANGE;
        for (SnapshotMessage.EnemyState e : snapshot.enemies()) {
            double dx = e.posX() - me.posX();
            double dy = e.posY() - me.posY();
            double d2 = dx * dx + dy * dy;
            if (d2 < bestDistance) {
                bestDistance = d2;
                best = new double[]{dx, dy};
            }
        }
        return best;
    }

    private static int toAimSteps(double radians) {
        int steps = (int) Math.round(radians / (2 * Math.PI) * InputCommand.AIM_STEPS);
        return Math.floorMod(steps, InputCommand.AIM_STEPS);
    }

    /** INPUT з усіма непідтвердженими командами, але не більше чотирьох останніх. */
    private void sendInput() {
        int newest = nextCommandSeq - 1;
        int first = Math.min(newest, Math.max(firstUnackedCommandSeq, newest - InputMessage.MAX_COMMANDS + 1));
        List<InputCommand> commands = new ArrayList<>(newest - first + 1);
        for (int seq = first; seq <= newest; seq++) {
            // Повторні (ще не підтверджені) команди їдуть у новому пакеті поруч із новою, тож їхній
            // тік огляду треба перерахувати відносно найновішого, а не брати збережене зміщення.
            InputCommand c = commandHistory[seq % commandHistory.length];
            int offset = Math.clamp(lastSnapshotTick - commandViewTicks[seq % commandViewTicks.length], 0, 63);
            commands.add(new InputCommand(c.moveX(), c.moveY(), c.aimAngle(), c.buttons(), offset));
        }
        InputMessage input = new InputMessage(lastSnapshotTick, lastSnapshotTick, first, commands);
        beginSequenced(PacketType.INPUT);
        BitWriter bits = packet.bits();
        input.write(bits);
        packet.endBits(bits);
        finishSequenced(System.nanoTime());
    }

    private ByteBuffer beginSequenced(PacketType type) {
        currentSequence = sentLog.nextSequence();
        return packet.begin(new PacketHeader(type, sessionKey, currentSequence, received.ack(), received.ackBits()));
    }

    private void finishSequenced(long now) {
        int length = packet.seal();
        sentLog.onSent(currentSequence, now);
        send(length);
    }

    private void sendDisconnect() {
        for (int i = 0; i < 3; i++) {
            new ReasonMessage(DisconnectReason.CLIENT_QUIT).write(beginSequenced(PacketType.DISCONNECT));
            finishSequenced(System.nanoTime());
        }
    }

    private double rttOrDefault() {
        return sentLog.rtt().hasSample() ? sentLog.rtt().rttMillis() : 100.0;
    }

    private static long nowMicros() {
        return System.nanoTime() / 1_000;
    }

    // ------------------------------------------------------------------------------------
    // Статистика для звітів і тестів
    // ------------------------------------------------------------------------------------

    public String name() {
        return name;
    }

    public State state() {
        return state;
    }

    public DisconnectReason disconnectReason() {
        return disconnectReason;
    }

    public int clientIndex() {
        return clientIndex;
    }

    public SnapshotMessage lastSnapshot() {
        return lastSnapshot;
    }

    public long snapshotsReceived() {
        return snapshotsReceived;
    }

    public int kills() {
        return kills;
    }

    public int timesDowned() {
        return timesDowned;
    }

    public long eventsReceived() {
        return eventsReceived;
    }

    public long bytesReceived() {
        return bytesReceived;
    }

    public long bytesSent() {
        return bytesSent;
    }

    /** RTT за PING/PONG. Рахується лише з потоку бота, тут читається «приблизно». */
    public double pingRttMillis() {
        return pingRtt.rttMillis();
    }

    /** Скільки снапшотів довелося викинути через відсутній baseline (має бути ≈0). */
    public long snapshotsWithoutBaseline() {
        SnapshotDecoder d = decoder;
        return d == null ? 0 : d.missingBaseline();
    }

    /** Скільки снарядів бот зараз «веде» за подіями (у режимі projectiles: events). */
    public int trackedProjectiles() {
        return trackedProjectiles.size();
    }

    public long projectileSpawnEvents() {
        return projectileSpawnEvents;
    }

    /** Підсумок матчу, якщо сервер його вже надіслав. */
    public MatchEnd matchEnd() {
        return matchEnd;
    }

    public int upgradesChosen() {
        return upgradesChosen;
    }

    public List<ReliableMessage> reliableReceived() {
        return List.copyOf(reliableReceived);
    }

    @Override
    public void close() throws IOException {
        running = false;
        try {
            thread.join(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        // Даємо емулятору доставити DISCONNECT, якщо в нього ввімкнена затримка.
        LockSupport.parkNanos(outboundNet.settings().latencyMillis() * 2_000_000L);
        inboundNet.close();
        outboundNet.close();
        channel.close();
    }
}
