package ua.diploma.survivors.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Застосунок стартує, міграції застосовуються, Hibernate згоден зі схемою ({@code ddl-auto: validate}). */
class BackendApplicationTest extends BackendTestBase {

    @Test
    void flywayCreatesSchema() {
        List<String> tables = jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' ORDER BY table_name",
                String.class);

        assertThat(tables).contains(
                "users", "player_profiles", "player_stats", "refresh_tokens", "unlockables",
                "player_unlocks", "matches", "match_participants", "match_results");
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        get("/actuator/health", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
