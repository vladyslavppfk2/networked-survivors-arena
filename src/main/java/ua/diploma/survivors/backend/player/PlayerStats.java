package ua.diploma.survivors.backend.player;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/** Агрегати по всіх матчах гравця. Дублюють match_participants, зате профіль читається одним рядком. */
@Entity
@Table(name = "player_stats")
class PlayerStats {

    @Id
    private UUID userId;
    private int matchesPlayed;
    private int matchesWon;
    private long totalKills;
    private long totalDamageDealt;
    private long bestSurvivalMs;

    protected PlayerStats() {
    }

    PlayerStats(UUID userId) {
        this.userId = userId;
    }

    UUID getUserId() {
        return userId;
    }

    int getMatchesPlayed() {
        return matchesPlayed;
    }

    int getMatchesWon() {
        return matchesWon;
    }

    long getTotalKills() {
        return totalKills;
    }

    long getTotalDamageDealt() {
        return totalDamageDealt;
    }

    long getBestSurvivalMs() {
        return bestSurvivalMs;
    }
}
