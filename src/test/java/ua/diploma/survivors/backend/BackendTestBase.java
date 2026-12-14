package ua.diploma.survivors.backend;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ua.diploma.survivors.protocol.token.Ed25519Keys;

/**
 * Спільна основа інтеграційних тестів: увесь застосунок, справжній PostgreSQL тієї ж версії,
 * що в docker-compose, і запити через HTTP-шар разом із фільтрами безпеки.
 * Контейнер і Spring-контекст одні на всі класи, тому кожен тест реєструє власних гравців.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@Import(BackendTestBase.TestClockConfig.class)
public abstract class BackendTestBase {

    protected static final String GAME_SERVER_SECRET = "test-game-server-secret";
    protected static final String PASSWORD = "correct horse battery";
    protected static final KeyPair TOKEN_KEYS = Ed25519Keys.generate();
    private static final AtomicInteger NEXT_USER = new AtomicInteger();

    /** Запускається один раз і живе до кінця JVM; прибирає його Testcontainers (Ryuk). */
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        POSTGRES.start();
        Path key = Files.createTempFile("connect-token", ".key");
        Files.writeString(key, Ed25519Keys.encode(TOKEN_KEYS.getPrivate()));
        key.toFile().deleteOnExit();
        registry.add("survivors.game-server.connect-token-private-key-file", key::toString);
        registry.add("survivors.game-server.secret", () -> GAME_SERVER_SECRET);
        registry.add("survivors.auth.jwt-secret", () -> "test-jwt-secret-test-jwt-secret-0123");
        registry.add("survivors.auth.rate-limit-per-minute", () -> 100_000);
    }

    /** Годинник, який можна перевести вперед, не чекаючи по-справжньому. */
    public static final class TestClock extends Clock {
        private volatile Duration offset = Duration.ZERO;

        public void advance(Duration by) {
            offset = offset.plus(by);
        }

        public void reset() {
            offset = Duration.ZERO;
        }

        @Override
        public Instant instant() {
            return Instant.now().plus(offset);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @TestConfiguration
    static class TestClockConfig {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    protected record Player(UUID id, String username, String accessToken, String refreshToken) {
    }

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected TestClock clock;

    protected Player newPlayer() throws Exception {
        String username = "player_" + NEXT_USER.incrementAndGet();
        UUID id = UUID.fromString(read(post("/api/v1/auth/register", null, """
                {"username":"%s","email":"%s@example.com","password":"%s","displayName":"Гравець"}"""
                .formatted(username, username, PASSWORD)), "$.userId"));
        ResultActions login = login(username, PASSWORD);
        return new Player(id, username, read(login, "$.accessToken"), read(login, "$.refreshToken"));
    }

    /** Золото «з минулих матчів», разом із рядком журналу — як при справжній нагороді. */
    protected void giveGold(Player player, int amount) {
        jdbc.update("insert into gold_transactions (user_id, amount) values (?, ?)", player.id(), amount);
        jdbc.update("update player_profiles set gold = gold + ? where user_id = ?", amount, player.id());
    }

    protected ResultActions login(String login, String password) throws Exception {
        return post("/api/v1/auth/login", null, """
                {"login":"%s","password":"%s"}""".formatted(login, password));
    }

    protected ResultActions get(String path, Player as) throws Exception {
        return send(HttpMethod.GET, path, bearer(as), null);
    }

    protected ResultActions post(String path, Player as, String json) throws Exception {
        return send(HttpMethod.POST, path, bearer(as), json);
    }

    /** Запит від імені game server-а. */
    protected ResultActions postInternal(String path, String json) throws Exception {
        return send(HttpMethod.POST, path, "Bearer " + GAME_SERVER_SECRET, json);
    }

    protected ResultActions send(HttpMethod method, String path, String authorization, String json) throws Exception {
        MockHttpServletRequestBuilder builder = request(method, path);
        if (authorization != null) {
            builder.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        if (json != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mvc.perform(builder);
    }

    protected static String read(ResultActions result, String path) throws Exception {
        Object value = JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
        return String.valueOf(value);
    }

    private static String bearer(Player player) {
        return player == null ? null : "Bearer " + player.accessToken();
    }
}
