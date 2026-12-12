package ua.diploma.survivors.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.ResultActions;

class AuthApiTest extends BackendTestBase {

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void registeredPlayerCanLogInByNameOrEmailInAnyCase() throws Exception {
        Player player = newPlayer();

        login(player.username().toUpperCase(), PASSWORD).andExpect(status().isOk());
        login(player.username() + "@EXAMPLE.com", PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiresIn").value(900));
        get("/api/v1/profiles/me", player)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Гравець"))
                .andExpect(jsonPath("$.level").value(1));
    }

    @Test
    void passwordAndRefreshTokenAreNotStoredInPlainText() throws Exception {
        Player player = newPlayer();

        assertThat(jdbc.queryForObject("select password_hash from users where id = ?", String.class, player.id()))
                .startsWith("$2").doesNotContain(PASSWORD);
        assertThat(jdbc.queryForObject("select encode(token_hash, 'escape') from refresh_tokens where user_id = ?",
                String.class, player.id())).doesNotContain(player.refreshToken());
    }

    @Test
    void duplicateNameIsRejectedEvenInDifferentCase() throws Exception {
        Player player = newPlayer();

        register(player.username().toUpperCase(), "other@example.com", PASSWORD, "X")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USERNAME_TAKEN"));
        register("another_name", player.username() + "@example.com", PASSWORD, "X")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    }

    @Test
    void invalidRegistrationListsBadFields() throws Exception {
        // 17 кириличних літер — це 34 байти: у connect token таке ім'я вже не влізе.
        register("a b", "not-an-email", "short", "я".repeat(17))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fields.username").exists())
                .andExpect(jsonPath("$.fields.email").exists())
                .andExpect(jsonPath("$.fields.password").exists())
                .andExpect(jsonPath("$.fields.displayName").exists());
    }

    @Test
    void wrongPasswordAndUnknownUserLookTheSame() throws Exception {
        Player player = newPlayer();

        String wrongPassword = read(login(player.username(), "wrong password").andExpect(status().isUnauthorized()), "$");
        String unknownUser = read(login("nobody_here", PASSWORD).andExpect(status().isUnauthorized()), "$");

        assertThat(wrongPassword).isEqualTo(unknownUser);
    }

    @Test
    void refreshRotatesTokenAndReuseRevokesEverything() throws Exception {
        Player player = newPlayer();
        String second = read(refresh(player.refreshToken()).andExpect(status().isOk()), "$.refreshToken");
        assertThat(second).isNotEqualTo(player.refreshToken());

        // Старий токен з'явився вдруге — хтось його вкрав. Перестає діяти і новий.
        refresh(player.refreshToken()).andExpect(status().isUnauthorized());
        refresh(second).andExpect(status().isUnauthorized());
    }

    @Test
    void refreshTokenExpiresAndLogoutRevokesIt() throws Exception {
        Player leaving = newPlayer();
        post("/api/v1/auth/logout", null, refreshBody(leaving.refreshToken())).andExpect(status().isNoContent());
        refresh(leaving.refreshToken()).andExpect(status().isUnauthorized());

        Player idle = newPlayer();
        clock.advance(Duration.ofDays(31));
        refresh(idle.refreshToken()).andExpect(status().isUnauthorized());
    }

    @Test
    void playerEndpointsRequireValidToken() throws Exception {
        get("/api/v1/profiles/me", null).andExpect(status().isUnauthorized());
        send(HttpMethod.GET, "/api/v1/profiles/me", "Bearer garbage", null).andExpect(status().isUnauthorized());
        // Секрет game server-а не відкриває API гравців.
        send(HttpMethod.GET, "/api/v1/profiles/me", "Bearer " + GAME_SERVER_SECRET, null)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void displayNameCanBeChanged() throws Exception {
        Player player = newPlayer();
        String auth = "Bearer " + player.accessToken();

        send(HttpMethod.PATCH, "/api/v1/profiles/me", auth, "{\"displayName\":\"  Нове ім'я \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Нове ім'я"));
        send(HttpMethod.PATCH, "/api/v1/profiles/me", auth, "{\"displayName\":\"   \"}")
                .andExpect(status().isBadRequest());
    }

    private ResultActions register(String username, String email,
            String password, String displayName) throws Exception {
        return post("/api/v1/auth/register", null, """
                {"username":"%s","email":"%s","password":"%s","displayName":"%s"}"""
                .formatted(username, email, password, displayName));
    }

    private ResultActions refresh(String token) throws Exception {
        return post("/api/v1/auth/refresh", null, refreshBody(token));
    }

    private static String refreshBody(String token) {
        return "{\"refreshToken\":\"" + token + "\"}";
    }
}
