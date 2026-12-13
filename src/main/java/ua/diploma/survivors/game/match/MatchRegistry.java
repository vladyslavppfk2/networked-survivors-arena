package ua.diploma.survivors.game.match;

import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.diploma.survivors.game.ConfigException;
import ua.diploma.survivors.game.ServerConfig;
import ua.diploma.survivors.game.net.ConnectionTable;
import ua.diploma.survivors.game.net.PacketSender;
import ua.diploma.survivors.game.sim.GameMap;
import ua.diploma.survivors.protocol.token.ConnectToken;

/**
 * Усі активні матчі сервера.
 *
 * <p>Матч створюється «ліниво» — коли до нього підключається перший гравець з валідним токеном.
 * Окремого запиту «створи матч» від backend немає: усе потрібне (id, roster) вже є в токені,
 * який backend підписав (ADR-006).
 */
public final class MatchRegistry {

    private static final Logger log = LoggerFactory.getLogger(MatchRegistry.class);

    private final ServerConfig config;
    private final GameMap map;
    private final PacketSender sender;
    private final ConnectionTable connections;
    private final MetricsSink metrics;
    private final MatchReporter reporter;
    private final ConcurrentHashMap<UUID, Match> matches = new ConcurrentHashMap<>();

    public MatchRegistry(ServerConfig config, PacketSender sender, ConnectionTable connections, MetricsSink metrics,
                         MatchReporter reporter) {
        this.config = config;
        this.map = loadMap(config.simulation());
        this.sender = sender;
        this.connections = connections;
        this.metrics = metrics;
        this.reporter = reporter;
    }

    /** Карту читаємо на старті сервера: зіпсований файл має зупинити запуск, а не перший матч. */
    private static GameMap loadMap(ServerConfig.Simulation simulation) {
        if (!simulation.hasMap()) {
            return GameMap.open(simulation.arenaHalfSize());
        }
        GameMap map = GameMap.load(simulation.map());
        if (map.halfSize != simulation.arenaHalfSize()) {
            throw new ConfigException("simulation.arenaHalfSize must be " + map.halfSize + " for map " + map.name);
        }
        return map;
    }

    /** Повертає існуючий матч або запускає новий; {@code null}, якщо сервер уже на межі. */
    public Match findOrCreate(ConnectToken token) {
        Match existing = matches.get(token.matchId());
        if (existing != null) {
            return existing;
        }
        // Перевірка ліміту і створення — в одній атомарній операції, щоб два одночасні
        // гравці не створили два різні матчі з однаковим id.
        return matches.computeIfAbsent(token.matchId(), id -> {
            if (matches.size() >= config.simulation().maxMatches()) {
                log.warn("Match limit {} reached, cannot create match {}", config.simulation().maxMatches(), id);
                return null;
            }
            Match match = new Match(id, token.roster(), config, map, sender, connections, metrics, reporter,
                    this::onClosed);
            match.start();
            log.info("Match {} created for {} players", id, token.roster().size());
            return match;
        });
    }

    private void onClosed(Match match) {
        matches.remove(match.id(), match);
        log.info("Match {} closed", match.id());
    }

    public Collection<Match> active() {
        return matches.values();
    }

    public void closeAll() {
        for (Match match : matches.values()) {
            match.shutdown();
        }
    }
}
