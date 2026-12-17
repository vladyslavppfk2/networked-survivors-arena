package ua.diploma.survivors.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.ResultActions;
import ua.diploma.survivors.backend.match.MatchService;
import ua.diploma.survivors.protocol.Gear;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Loadout;
import ua.diploma.survivors.protocol.token.ConnectToken;
import ua.diploma.survivors.protocol.token.ConnectTokens;

/** Шлях гравця від лобі до історії матчів — очима клієнта і game server-а. */
class LobbyAndMatchApiTest extends BackendTestBase {

    @Autowired
    MatchService matches;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void fullPathFromLobbyToHistory() throws Exception {
        Player host = newPlayer();
        Player guest = newPlayer();
        String code = createLobby(host);
        post(lobby(code.toLowerCase()) + "/join", guest, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members.length()").value(2))
                .andExpect(jsonPath("$.members[0].host").value(true))
                .andExpect(jsonPath("$.members[1].host").value(false));

        post(lobby(code) + "/start", host, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ALL_READY"));
        post(lobby(code) + "/hero", guest, "{\"hero\":\"KNIGHT\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members[0].hero").value("ARCHER"))
                .andExpect(jsonPath("$.members[1].hero").value("KNIGHT"));
        ready(code, host);
        ready(code, guest);
        giveGold(guest, 800);
        post("/api/v1/shop/items/SPEAR/buy", guest, null).andExpect(status().isOk());
        post("/api/v1/shop/loadouts/KNIGHT", guest, "{\"weapon\":\"SPEAR\"}").andExpect(status().isOk());
        jdbc.update("insert into hero_progress (user_id, hero, experience) values (?, 'KNIGHT', 900)", guest.id()); // рівень 3 — два очки
        post("/api/v1/heroes/KNIGHT/talents", guest, "{\"talents\":3}").andExpect(status().isOk());
        post(lobby(code) + "/start", guest, null).andExpect(status().isForbidden());
        post(lobby(code) + "/start", host, null).andExpect(status().isAccepted());

        // Контракт з game server-ом: квиток перевіряється тим самим кодом, що й на сервері.
        ResultActions view = get(lobby(code), guest).andExpect(jsonPath("$.state").value("IN_MATCH"));
        ConnectToken token = ConnectTokens.verify(
                Base64.getDecoder().decode(read(view, "$.matchTicket.connectToken")),
                TOKEN_KEYS.getPublic(), System.currentTimeMillis());
        assertThat(token.userId()).isEqualTo(guest.id());
        assertThat(token.displayName()).isEqualTo("Гравець");
        assertThat(token.roster()).containsExactly(host.id(), guest.id());
        Loadout spearman = new Loadout(Hero.KNIGHT, Gear.SPEAR, null, 3);
        assertThat(token.loadout()).isEqualTo(spearman);
        UUID matchId = token.matchId();

        // Переодягнувся посеред матчу — новий квиток усе одно зі старим спорядженням.
        post("/api/v1/shop/loadouts/KNIGHT", guest, "{}").andExpect(status().isOk());
        assertThat(ConnectTokens.verify(
                Base64.getDecoder().decode(read(get(lobby(code), guest), "$.matchTicket.connectToken")),
                TOKEN_KEYS.getPublic(), System.currentTimeMillis()).loadout()).isEqualTo(spearman);

        // Матч іде — героя вже не змінити.
        post(lobby(code) + "/hero", guest, "{\"hero\":\"MAGE\"}").andExpect(status().isConflict());

        postInternal(internal(matchId) + "/started", null).andExpect(status().isNoContent());
        assertThat(statusOf(matchId)).isEqualTo("RUNNING");

        clock.advance(Duration.ofMinutes(2));
        String report = report("VICTORY", 60_000, 50, 80,
                participant(host.id(), 30, 320), participant(guest.id(), 20, 90));
        postInternal(internal(matchId) + "/result", report).andExpect(status().isOk());
        // Game server не дочекався відповіді й повторив звіт — нічого не подвоюється.
        postInternal(internal(matchId) + "/result", report).andExpect(status().isOk());

        get("/api/v1/profiles/me", host)
                .andExpect(jsonPath("$.experience").value(320))
                .andExpect(jsonPath("$.level").value(3));
        // Досвід іде й героєві, яким грали: господар — лучниця, гість — лицар.
        get("/api/v1/heroes", host).andExpect(jsonPath("$.heroes[1].experience").value(320))
                .andExpect(jsonPath("$.heroes[0].experience").value(0));
        get("/api/v1/heroes", guest).andExpect(jsonPath("$.heroes[0].experience").value(990));
        // 3 хвилі × 10 + 50 вбитих / 10 + перемога 100 + сундуки 85 — обом однаково і один раз.
        for (Player player : new Player[] {host, guest}) {
            get("/api/v1/shop", player).andExpect(jsonPath("$.gold").value(220));
        }
        get("/api/v1/players/" + host.id() + "/stats", guest)
                .andExpect(jsonPath("$.matchesPlayed").value(1))
                .andExpect(jsonPath("$.matchesWon").value(1))
                .andExpect(jsonPath("$.totalKills").value(30))
                .andExpect(jsonPath("$.bestSurvivalMs").value(50_000));
        get("/api/v1/players/" + guest.id() + "/matches", guest)
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].matchId").value(matchId.toString()))
                .andExpect(jsonPath("$.items[0].outcome").value("VICTORY"))
                .andExpect(jsonPath("$.items[0].kills").value(20))
                .andExpect(jsonPath("$.items[0].hero").exists())
                .andExpect(jsonPath("$.items[0].goldGained").isNumber());
        get("/api/v1/matches/" + matchId, host)
                .andExpect(jsonPath("$.status").value("FINISHED"))
                .andExpect(jsonPath("$.result.totalEnemiesKilled").value(50))
                .andExpect(jsonPath("$.participants[?(@.hero == 'KNIGHT')].kills").value(20))
                .andExpect(jsonPath("$.participants[0].goldGained").value(220))
                .andExpect(jsonPath("$.participants.length()").value(2));

        // Лобі знову відкрите — можна грати ще раз тим самим складом.
        get(lobby(code), host)
                .andExpect(jsonPath("$.state").value("OPEN"))
                .andExpect(jsonPath("$.matchTicket").doesNotExist())
                .andExpect(jsonPath("$.members[0].ready").value(false));
    }

    @Test
    void unknownHeroIsRejected() throws Exception {
        Player player = newPlayer();
        String code = createLobby(player);
        post(lobby(code) + "/hero", player, "{\"hero\":\"DRAGON\"}").andExpect(status().isBadRequest());
        post(lobby(code) + "/hero", player, "{}").andExpect(status().isBadRequest());
        post(lobby(code) + "/hero", newPlayer(), "{\"hero\":\"MAGE\"}").andExpect(status().is4xxClientError());
    }

    @Test
    void differentReportForClosedMatchIsRejected() throws Exception {
        Player player = newPlayer();
        UUID matchId = startSoloMatch(player);
        clock.advance(Duration.ofMinutes(2));
        postInternal(internal(matchId) + "/result", report("DEFEAT", 60_000, 5, 9, participant(player.id(), 5, 10)))
                .andExpect(status().isOk());

        postInternal(internal(matchId) + "/result", report("DEFEAT", 60_000, 5, 9, participant(player.id(), 4, 10)))
                .andExpect(status().isConflict());
        get("/api/v1/players/" + player.id() + "/stats", player)
                .andExpect(jsonPath("$.totalKills").value(5))
                .andExpect(jsonPath("$.matchesWon").value(0));
    }

    @Test
    void implausibleReportIsRejectedAndLeavesNoTrace() throws Exception {
        Player player = newPlayer();
        UUID matchId = startSoloMatch(player);

        // Матч щойно створено, а звіт стверджує, що він тривав годину.
        postInternal(internal(matchId) + "/result",
                report("VICTORY", 3_600_000, 5, 9, participant(player.id(), 5, 10)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("REPORT_REJECTED"));

        assertThat(statusOf(matchId)).isEqualTo("REJECTED");
        get("/api/v1/players/" + player.id() + "/stats", player).andExpect(jsonPath("$.matchesPlayed").value(0));
        get("/api/v1/players/" + player.id() + "/matches", player).andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void abortedMatchIsInHistoryButGivesNoExperience() throws Exception {
        Player player = newPlayer();
        UUID matchId = startSoloMatch(player);

        postInternal(internal(matchId) + "/result", """
                {"outcome":"ABORTED","wavesReached":0,"durationMs":0,"totalEnemiesKilled":0,"totalEnemiesSpawned":0,
                 "chestGold":0,
                 "participants":[{"userId":"%s","kills":0,"damageDealt":0,"damageReceived":0,"experienceGained":40,
                                  "survivalTimeMs":0,"finalStatus":"DISCONNECTED"}]}""".formatted(player.id()))
                .andExpect(status().isOk());

        assertThat(statusOf(matchId)).isEqualTo("ABORTED");
        get("/api/v1/profiles/me", player).andExpect(jsonPath("$.experience").value(0));
        get("/api/v1/players/" + player.id() + "/matches", player)
                .andExpect(jsonPath("$.items[0].outcome").value("ABORTED"));
    }

    @Test
    void newLevelOpensUnlockables() throws Exception {
        jdbc.update("insert into unlockables values ('test-level-2', 'WEAPON', 2), ('test-level-50', 'WEAPON', 50)");
        try {
            Player player = newPlayer();
            UUID matchId = startSoloMatch(player);
            clock.advance(Duration.ofMinutes(2));
            postInternal(internal(matchId) + "/result",
                    report("DEFEAT", 60_000, 5, 9, participant(player.id(), 5, 100))).andExpect(status().isOk());

            get("/api/v1/profiles/me", player)
                    .andExpect(jsonPath("$.unlocks.length()").value(1))
                    .andExpect(jsonPath("$.unlocks[0]").value("test-level-2"));
        } finally {
            jdbc.update("delete from player_unlocks where unlockable_code like 'test-level-%'");
            jdbc.update("delete from unlockables where code like 'test-level-%'");
        }
    }

    @Test
    void strangerCannotSeeMatchOrLobby() throws Exception {
        Player player = newPlayer();
        Player stranger = newPlayer();
        String code = createLobby(player);
        ready(code, player);
        post(lobby(code) + "/start", player, null);
        UUID matchId = UUID.fromString(read(get(lobby(code), player), "$.matchTicket.matchId"));

        get("/api/v1/matches/" + matchId, stranger).andExpect(status().isNotFound());
        get(lobby(code), stranger).andExpect(status().isForbidden());
        post(lobby(code) + "/join", stranger, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOBBY_IN_MATCH"));
    }

    @Test
    void internalEndpointsAcceptOnlyGameServerSecret() throws Exception {
        Player player = newPlayer();
        String path = internal(startSoloMatch(player)) + "/started";

        send(HttpMethod.POST, path, null, null).andExpect(status().isUnauthorized());
        send(HttpMethod.POST, path, "Bearer wrong", null).andExpect(status().isUnauthorized());
        post(path, player, null).andExpect(status().isUnauthorized());
        postInternal(internal(UUID.randomUUID()) + "/started", null).andExpect(status().isNotFound());
    }

    @Test
    void fifthPlayerDoesNotFit() throws Exception {
        String code = createLobby(newPlayer());
        for (int i = 0; i < 3; i++) {
            post(lobby(code) + "/join", newPlayer(), null).andExpect(status().isOk());
        }
        post(lobby(code) + "/join", newPlayer(), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOBBY_FULL"));
    }

    @Test
    void hostRolePassesOnAndEmptyLobbyDisappears() throws Exception {
        Player host = newPlayer();
        Player guest = newPlayer();
        String code = createLobby(host);
        post(lobby(code) + "/join", guest, null);

        // Створив нове лобі — отже, зі старого вийшов.
        createLobby(host);
        get(lobby(code), guest)
                .andExpect(jsonPath("$.members.length()").value(1))
                .andExpect(jsonPath("$.members[0].host").value(true));

        post(lobby(code) + "/leave", guest, null).andExpect(status().isNoContent());
        get(lobby(code), guest).andExpect(status().isNotFound());
    }

    @Test
    void matchWithoutReportIsEventuallyAborted() throws Exception {
        Player player = newPlayer();
        UUID matchId = startSoloMatch(player);

        matches.abortStale();
        assertThat(statusOf(matchId)).isEqualTo("ALLOCATED");
        clock.advance(Duration.ofHours(3));
        matches.abortStale();
        assertThat(statusOf(matchId)).isEqualTo("ABORTED");
    }

    @Test
    void historyPageSizeIsLimited() throws Exception {
        Player player = newPlayer();
        get("/api/v1/players/" + player.id() + "/matches?size=1000", player).andExpect(status().isBadRequest());
        get("/api/v1/players/not-a-uuid/matches", player).andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------------------------

    private String createLobby(Player host) throws Exception {
        return read(post("/api/v1/lobbies", host, null).andExpect(status().isCreated()), "$.lobbyCode");
    }

    private void ready(String code, Player player) throws Exception {
        post(lobby(code) + "/ready", player, "{\"ready\":true}").andExpect(status().isOk());
    }

    private UUID startSoloMatch(Player player) throws Exception {
        String code = createLobby(player);
        ready(code, player);
        post(lobby(code) + "/start", player, null).andExpect(status().isAccepted());
        return UUID.fromString(read(get(lobby(code), player), "$.matchTicket.matchId"));
    }

    private String statusOf(UUID matchId) {
        return jdbc.queryForObject("select status from matches where id = ?", String.class, matchId);
    }

    private static String lobby(String code) {
        return "/api/v1/lobbies/" + code;
    }

    private static String internal(UUID matchId) {
        return "/internal/matches/" + matchId;
    }

    private static String participant(UUID userId, int kills, int experience) {
        return """
                {"userId":"%s","kills":%d,"damageDealt":1000,"damageReceived":50,"experienceGained":%d,
                 "survivalTimeMs":50000,"finalStatus":"DIED"}""".formatted(userId, kills, experience);
    }

    private static String report(String outcome, long durationMs, int killed, int spawned, String... participants) {
        return """
                {"outcome":"%s","wavesReached":3,"durationMs":%d,"totalEnemiesKilled":%d,"totalEnemiesSpawned":%d,
                 "chestGold":85,"participants":[%s]}"""
                .formatted(outcome, durationMs, killed, spawned, String.join(",", List.of(participants)));
    }
}
