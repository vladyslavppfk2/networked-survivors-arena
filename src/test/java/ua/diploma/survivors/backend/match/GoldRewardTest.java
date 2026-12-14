package ua.diploma.survivors.backend.match;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.backend.match.MatchReport.FinalStatus;
import ua.diploma.survivors.backend.match.MatchReport.Outcome;
import ua.diploma.survivors.backend.match.MatchReport.ParticipantReport;

class GoldRewardTest {

    @Test
    void victoryPaysForWavesKillsAndChests() {
        assertThat(gold(Outcome.VICTORY, 300_000, FinalStatus.SURVIVED, 300_000)).isEqualTo(50 + 23 + 100 + 60);
    }

    @Test
    void defeatPaysWithoutVictoryBonus() {
        assertThat(gold(Outcome.DEFEAT, 300_000, FinalStatus.DIED, 10_000)).isEqualTo(50 + 23 + 60);
    }

    @Test
    void whoLeftGetsShareOfTime() {
        assertThat(gold(Outcome.DEFEAT, 300_000, FinalStatus.DISCONNECTED, 150_000)).isEqualTo(133 / 2);
    }

    @Test
    void shortOrAbortedMatchPaysNothing() {
        assertThat(gold(Outcome.DEFEAT, 59_999, FinalStatus.DIED, 59_999)).isZero();
        assertThat(gold(Outcome.ABORTED, 300_000, FinalStatus.DISCONNECTED, 300_000)).isZero();
    }

    private static int gold(Outcome outcome, long durationMs, FinalStatus status, long survivalMs) {
        ParticipantReport player = new ParticipantReport(new UUID(0, 1), 0, 0, 0, 0, survivalMs, status);
        return GoldReward.of(new MatchReport(outcome, 5, durationMs, 239, 300, 60, List.of(player)), player);
    }
}
