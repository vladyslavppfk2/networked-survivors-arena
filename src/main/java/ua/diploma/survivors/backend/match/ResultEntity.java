package ua.diploma.survivors.backend.match;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import ua.diploma.survivors.backend.match.MatchReport.Outcome;

/** Підсумок матчу. Існує, лише якщо звіт пройшов перевірку. */
@Entity
@Table(name = "match_results")
class ResultEntity {

    @Id
    private UUID matchId;
    @Enumerated(EnumType.STRING)
    private Outcome outcome;
    private int wavesReached;
    private int totalEnemiesKilled;
    private int totalEnemiesSpawned;
    private long totalDurationMs;
    private int chestGold;

    protected ResultEntity() {
    }

    ResultEntity(UUID matchId, MatchReport report) {
        this.matchId = matchId;
        this.outcome = report.outcome();
        this.wavesReached = report.wavesReached();
        this.totalEnemiesKilled = report.totalEnemiesKilled();
        this.totalEnemiesSpawned = report.totalEnemiesSpawned();
        this.totalDurationMs = report.durationMs();
        this.chestGold = report.chestGold();
    }

    boolean sameAs(MatchReport report) {
        return outcome == report.outcome()
                && wavesReached == report.wavesReached()
                && totalEnemiesKilled == report.totalEnemiesKilled()
                && totalEnemiesSpawned == report.totalEnemiesSpawned()
                && totalDurationMs == report.durationMs()
                && chestGold == report.chestGold();
    }

    Outcome getOutcome() {
        return outcome;
    }

    int getWavesReached() {
        return wavesReached;
    }

    int getTotalEnemiesKilled() {
        return totalEnemiesKilled;
    }

    int getTotalEnemiesSpawned() {
        return totalEnemiesSpawned;
    }

    long getTotalDurationMs() {
        return totalDurationMs;
    }
}
