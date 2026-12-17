package ua.diploma.survivors.backend.lobby;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import ua.diploma.survivors.backend.common.ApiException;
import ua.diploma.survivors.backend.common.BackendProperties;
import ua.diploma.survivors.backend.hero.HeroService;
import ua.diploma.survivors.backend.lobby.Lobby.Member;
import ua.diploma.survivors.backend.match.ConnectTokenIssuer.MatchTicket;
import ua.diploma.survivors.backend.match.ConnectTokenIssuer;
import ua.diploma.survivors.backend.match.MatchClosedEvent;
import ua.diploma.survivors.backend.match.MatchService.Entrant;
import ua.diploma.survivors.backend.match.MatchService;
import ua.diploma.survivors.backend.player.ProfileService;
import ua.diploma.survivors.backend.shop.ShopService;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.token.ConnectToken;

/**
 * Лобі живуть лише в пам'яті (ADR-012): це кілька хвилин очікування друзів, і після
 * перезапуску backend-а простіше створити нове, ніж відновлювати старе.
 *
 * <p>Усі методи під одним замком. Лобі одиниці, операції над ними — мікросекунди (найдовша,
 * старт матчу, це кілька INSERT), тож дрібніші замки дали б лише зайву складність.
 */
@Service
class LobbyService {

    static final int MAX_MEMBERS = ConnectToken.MAX_ROSTER;
    private static final int CODE_LENGTH = 6;
    /** Без 0/O та 1/I/L: код диктують голосом і переписують з екрана. */
    private static final String CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    private final ProfileService profiles;
    private final MatchService matches;
    private final ShopService shop;
    private final HeroService heroes;
    private final ConnectTokenIssuer tickets;
    private final BackendProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Lobby> lobbies = new HashMap<>();

    LobbyService(ProfileService profiles, MatchService matches, ShopService shop, HeroService heroes,
                 ConnectTokenIssuer tickets, BackendProperties properties, Clock clock) {
        this.profiles = profiles;
        this.matches = matches;
        this.shop = shop;
        this.heroes = heroes;
        this.tickets = tickets;
        this.properties = properties;
        this.clock = clock;
    }

    enum LobbyState { OPEN, IN_MATCH }

    record MemberView(UUID userId, String displayName, Hero hero, boolean ready, boolean host) {
    }

    /** {@code matchTicket} у кожного свій і з'являється, щойно матч стартував. */
    record LobbyView(String lobbyCode, LobbyState state, List<MemberView> members, MatchTicket matchTicket) {
    }

    /** Гравець може бути лише в одному лобі, тому з попереднього виходить автоматично. */
    synchronized LobbyView create(UUID userId) {
        String name = profiles.displayName(userId);
        leaveCurrent(userId);
        Lobby lobby = new Lobby(newCode());
        lobby.members.add(new Member(userId, name, clock.instant()));
        lobbies.put(lobby.code, lobby);
        return view(lobby, userId);
    }

    synchronized LobbyView join(String code, UUID userId) {
        Lobby lobby = find(code);
        Member existing = lobby.find(userId);
        if (existing != null) {
            existing.lastSeen = clock.instant();
            return view(lobby, userId);
        }
        requireOpen(lobby);
        if (lobby.members.size() >= MAX_MEMBERS) {
            throw ApiException.conflict("LOBBY_FULL", "Lobby already has " + MAX_MEMBERS + " players");
        }
        String name = profiles.displayName(userId);
        leaveCurrent(userId);
        lobby.members.add(new Member(userId, name, clock.instant()));
        return view(lobby, userId);
    }

    synchronized void leave(String code, UUID userId) {
        Lobby lobby = find(code);
        requireMember(lobby, userId);
        remove(lobby, userId);
    }

    synchronized LobbyView setReady(String code, UUID userId, boolean ready) {
        Lobby lobby = find(code);
        Member member = requireMember(lobby, userId);
        requireOpen(lobby);
        member.ready = ready;
        return view(lobby, userId);
    }

    /** Після старту героя не змінити: він уже записаний в учасниках матчу і в квитках. */
    synchronized LobbyView setHero(String code, UUID userId, Hero hero) {
        Lobby lobby = find(code);
        Member member = requireMember(lobby, userId);
        requireOpen(lobby);
        member.hero = hero;
        return view(lobby, userId);
    }

    synchronized LobbyView get(String code, UUID userId) {
        Lobby lobby = find(code);
        requireMember(lobby, userId);
        return view(lobby, userId);
    }

    synchronized void start(String code, UUID userId) {
        Lobby lobby = find(code);
        requireMember(lobby, userId);
        if (!lobby.hostId().equals(userId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_HOST", "Only the host can start the match");
        }
        requireOpen(lobby);
        if (!lobby.members.stream().allMatch(m -> m.ready)) {
            throw ApiException.conflict("NOT_ALL_READY", "Every player must be ready");
        }
        // Спорядження й дерево фіксуються на старті: зміни посеред матчу підуть уже в наступний.
        lobby.members.forEach(m -> m.matchLoadout = shop.loadout(m.userId, m.hero).withTalents(heroes.talents(m.userId, m.hero)));
        lobby.matchId = matches.create(lobby.members.stream().map(m -> new Entrant(m.userId, m.hero)).toList());
        lobby.matchRoster = lobby.members.stream().map(m -> m.userId).toList();
    }

    /** Викликається після коміту: доки результат не збережено, наступну гру не починаємо. */
    @TransactionalEventListener
    synchronized void onMatchClosed(MatchClosedEvent event) {
        for (Lobby lobby : lobbies.values()) {
            if (event.matchId().equals(lobby.matchId)) {
                lobby.matchClosed();
                // Поки йшов бій, клієнти могли не опитувати лобі — відлік неактивності починаємо знову.
                Instant now = clock.instant();
                lobby.members.forEach(m -> m.lastSeen = now);
            }
        }
    }

    /** Прибирає тих, хто закрив гру, не вийшовши з лобі: інакше їхнє «не готовий» блокувало б решту. */
    @Scheduled(fixedDelayString = "PT5S")
    synchronized void removeInactive() {
        Instant limit = clock.instant().minus(properties.lobby().memberTimeout());
        for (Lobby lobby : lobbies.values()) {
            if (!lobby.inMatch()) {
                lobby.members.removeIf(m -> m.lastSeen.isBefore(limit));
            }
        }
        lobbies.values().removeIf(l -> l.members.isEmpty());
    }

    // ------------------------------------------------------------------------------------

    private Lobby find(String code) {
        Lobby lobby = lobbies.get(code.toUpperCase(Locale.ROOT));
        if (lobby == null) {
            throw ApiException.notFound("LOBBY_NOT_FOUND", "No such lobby");
        }
        return lobby;
    }

    private static void requireOpen(Lobby lobby) {
        if (lobby.inMatch()) {
            throw ApiException.conflict("LOBBY_IN_MATCH", "The match has already started");
        }
    }

    /** Заодно відмічає, що учасник досі тут. */
    private Member requireMember(Lobby lobby, UUID userId) {
        Member member = lobby.find(userId);
        if (member == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_IN_LOBBY", "You are not in this lobby");
        }
        member.lastSeen = clock.instant();
        return member;
    }

    private void leaveCurrent(UUID userId) {
        for (Lobby lobby : List.copyOf(lobbies.values())) {
            remove(lobby, userId);
        }
    }

    private void remove(Lobby lobby, UUID userId) {
        lobby.members.removeIf(m -> m.userId.equals(userId));
        if (lobby.members.isEmpty()) {
            lobbies.remove(lobby.code);
        }
    }

    private LobbyView view(Lobby lobby, UUID viewer) {
        Member self = lobby.find(viewer);
        List<MemberView> members = lobby.members.stream()
                .map(m -> new MemberView(m.userId, m.displayName, m.hero, m.ready,
                        m.userId.equals(lobby.hostId())))
                .toList();
        // Квиток щоразу новий: він діє секунди, а гравцю може знадобитися перепідключитись посеред матчу.
        MatchTicket ticket = lobby.inMatch()
                ? tickets.issue(lobby.matchId, viewer, self.displayName, self.matchLoadout, lobby.matchRoster)
                : null;
        return new LobbyView(lobby.code, lobby.inMatch() ? LobbyState.IN_MATCH : LobbyState.OPEN, members, ticket);
    }

    private String newCode() {
        String code;
        do {
            StringBuilder sb = new StringBuilder(CODE_LENGTH);
            for (int i = 0; i < CODE_LENGTH; i++) {
                sb.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
            }
            code = sb.toString();
        } while (lobbies.containsKey(code));
        return code;
    }
}
