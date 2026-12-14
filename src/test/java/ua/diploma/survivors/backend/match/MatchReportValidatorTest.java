package ua.diploma.survivors.backend.match;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.backend.match.MatchReport.FinalStatus;
import ua.diploma.survivors.backend.match.MatchReport.Outcome;
import ua.diploma.survivors.backend.match.MatchReport.ParticipantReport;

class MatchReportValidatorTest {

    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);
    private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");

    private final MatchReportValidator validator = new MatchReportValidator(1_000);

    @Test
    void honestReportPasses() {
        assertThat(check(report(60_000, 30, 40, player(FIRST, 20, 5_000, 60_000), player(SECOND, 10, 100, 1_000))))
                .isEmpty();
    }

    @Test
    void eachRuleIsEnforced() {
        assertProblem(report(0, 1, 1, player(FIRST, 1, 1, 0)), "duration is zero");
        assertProblem(report(200_000, 1, 1, player(FIRST, 1, 1, 1)), "exceeds the time");
        assertProblem(report(60_000, 5, 4, player(FIRST, 1, 1, 1)), "than spawned");
        assertProblem(report(60_000, 1, 1), "no participants");
        assertProblem(report(60_000, 1, 1, player(new UUID(0, 9), 1, 1, 1)), "not in the roster");
        assertProblem(report(60_000, 5, 5, player(FIRST, 1, 1, 1), player(FIRST, 1, 1, 1)), "listed twice");
        assertProblem(report(60_000, 1, 1, player(FIRST, 1, 1, 60_001)), "survived longer");
        assertProblem(report(60_000, 1, 1, player(FIRST, 1, 10_001, 10_000)), "implausible damage");
        assertProblem(report(60_000, 5, 5, player(FIRST, 3, 1, 1), player(SECOND, 3, 1, 1)), "more kills");
    }

    @Test
    void impossibleChestGoldIsRejected() {
        MatchReport report = new MatchReport(Outcome.DEFEAT, 2, 60_000, 1, 1, 5000, List.of(player(FIRST, 1, 1, 1)));
        assertProblem(report, "gold");
    }

    private void assertProblem(MatchReport report, String expected) {
        assertThat(check(report)).hasValueSatisfying(problem -> assertThat(problem).contains(expected));
    }

    private Optional<String> check(MatchReport report) {
        return validator.findProblem(report, Set.of(FIRST, SECOND), CREATED, CREATED.plusSeconds(120));
    }

    private static MatchReport report(long durationMs, int killed, int spawned, ParticipantReport... players) {
        return new MatchReport(Outcome.DEFEAT, 1, durationMs, killed, spawned, 100, List.of(players));
    }

    private static ParticipantReport player(UUID id, int kills, long damage, long survivalMs) {
        return new ParticipantReport(id, kills, damage, 0, 0, survivalMs, FinalStatus.DIED);
    }
}
