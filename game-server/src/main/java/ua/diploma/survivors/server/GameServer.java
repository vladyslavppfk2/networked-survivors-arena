package ua.diploma.survivors.server;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.transport.NetworkConditioner;
import ua.diploma.survivors.server.admin.AdminHttpServer;
import ua.diploma.survivors.server.backend.HttpMatchReporter;
import ua.diploma.survivors.server.backend.MatchReporter;
import ua.diploma.survivors.server.config.ServerConfig;
import ua.diploma.survivors.server.match.Match;
import ua.diploma.survivors.server.match.MatchRegistry;
import ua.diploma.survivors.server.metrics.MetricsSink;
import ua.diploma.survivors.server.network.PacketSender;
import ua.diploma.survivors.server.network.UdpTransport;
import ua.diploma.survivors.server.session.ConnectionTable;
import ua.diploma.survivors.server.session.PacketRouter;

/**
 * Збирає сервер докупи. Ланцюжок вхідного пакета:
 *
 * <pre>
 * сокет → UdpTransport (net-io) → [емулятор мережі] → PacketRouter → черга Match → потік матчу
 * </pre>
 *
 * і вихідного:
 *
 * <pre>
 * потік матчу → PacketSender → [емулятор мережі] → UdpTransport → сокет
 * </pre>
 *
 * Емулятор мережі (ADR-009) вмикається лише конфігом; без нього пакети йдуть напряму.
 */
public final class GameServer implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(GameServer.class);

    private final ServerConfig config;
    private final UdpTransport transport;
    private final AdminHttpServer admin;
    private final NetworkConditioner inboundConditioner;
    private final NetworkConditioner outboundConditioner;
    private final MetricsSink metrics;
    private final MatchReporter reporter;
    private final MatchRegistry matches;
    private final ConnectionTable connections = new ConnectionTable();
    private final PacketRouter router;
    private final Instant startedAt = Instant.now();

    public GameServer(ServerConfig config, PublicKey connectTokenKey) throws IOException {
        this.config = config;
        ServerConfig.Network net = config.network();

        // Два окремі емулятори: вхід і вихід мають незалежні «удачі», як і справжня мережа.
        NetworkConditioner.Settings conditions = net.conditionerSettings();
        this.inboundConditioner = new NetworkConditioner(conditions, "net-sim-in");
        this.outboundConditioner = new NetworkConditioner(
                new NetworkConditioner.Settings(conditions.latencyMillis(), conditions.jitterMillis(),
                        conditions.lossPercent(), conditions.duplicatePercent(), conditions.seed() + 1),
                "net-sim-out");

        this.metrics = config.metrics().enabled()
                ? MetricsSink.toDirectory(Path.of(config.metrics().outputDir()))
                : MetricsSink.disabled();

        ServerConfig.Backend backend = config.backend();
        this.reporter = backend.enabled()
                ? new HttpMatchReporter(backend.baseUrl(), backend.secret(), Path.of(backend.pendingResultsDir()))
                : MatchReporter.NONE;

        // Транспорт створюємо першим, але запустимо лише в start() — коли router уже буде готовий.
        this.transport = new UdpTransport(new InetSocketAddress(net.bindAddress(), net.port()),
                (from, data, length) -> inboundConditioner.process(data, 0, length,
                        (d, offset, len) -> routerOnPacket(from, d, len)));

        PacketSender sender = (data, length, to) -> outboundConditioner.process(data, 0, length,
                (d, offset, len) -> transport.send(d, len, to));

        this.matches = new MatchRegistry(config, sender, connections, metrics, reporter);
        this.router = new PacketRouter(connectTokenKey, matches, connections, sender,
                net.maxPacketsPerSecondPerAddress());
        this.admin = new AdminHttpServer(new InetSocketAddress(net.bindAddress(), net.adminPort()), this::healthJson);
    }

    private void routerOnPacket(InetSocketAddress from, byte[] data, int length) {
        router.onPacket(from, data, length);
    }

    public void start() {
        transport.start();
        admin.start();
        log.info("Game server started: udp port={} admin port={} (/health) tick={}Hz snapshots={}Hz replication={}",
                transport.localAddress().getPort(), admin.localAddress().getPort(),
                config.simulation().tickRate(), config.simulation().snapshotRateHz(), config.replication());
        if (inboundConditioner.settings().latencyMillis() > 0 || inboundConditioner.settings().lossPercent() > 0) {
            log.warn("Network emulation is ON: {}", inboundConditioner.settings());
        }
        if (config.backend().enabled()) {
            log.info("Match results are reported to {}", config.backend().baseUrl());
        } else {
            log.info("backend.secret is not set: match results are not reported");
        }
        if (metrics.enabled()) {
            log.info("Metrics are written to {}", metrics.file().toAbsolutePath());
        }
    }

    public InetSocketAddress udpAddress() {
        return transport.localAddress();
    }

    public InetSocketAddress adminAddress() {
        return admin.localAddress();
    }

    public UdpTransport transport() {
        return transport;
    }

    public MatchRegistry matches() {
        return matches;
    }

    private String healthJson() {
        int players = 0;
        for (Match match : matches.active()) {
            players += match.connectedPlayers();
        }
        return """
                {"status":"UP","protocolVersion":%d,"uptimeSeconds":%d,"matches":%d,"players":%d,\
                "packetsReceived":%d,"packetsRejected":%d}"""
                .formatted(ProtocolConstants.PROTOCOL_VERSION,
                        Duration.between(startedAt, Instant.now()).toSeconds(),
                        matches.active().size(), players,
                        transport.packetsReceived(), transport.packetsRejected() + router.rejectedPackets());
    }

    @Override
    public void close() throws IOException {
        log.info("Game server stopping");
        admin.close();
        // Спершу матчі: вони ще мають надіслати гравцям DISCONNECT через живий транспорт.
        matches.closeAll();
        reporter.close();
        outboundConditioner.close();
        inboundConditioner.close();
        transport.close();
        metrics.close();
    }
}
