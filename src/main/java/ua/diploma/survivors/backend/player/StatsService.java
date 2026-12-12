package ua.diploma.survivors.backend.player;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.diploma.survivors.backend.common.ApiException;

@Service
public class StatsService {

    private final StatsRepository stats;

    StatsService(StatsRepository stats) {
        this.stats = stats;
    }

    public record StatsView(UUID userId, int matchesPlayed, int matchesWon, long totalKills,
                            long totalDamageDealt, long bestSurvivalMs) {
    }

    @Transactional
    public void create(UUID userId) {
        stats.save(new PlayerStats(userId));
    }

    @Transactional
    public void addMatch(UUID userId, boolean won, int kills, long damageDealt, long survivalMs) {
        stats.addMatch(userId, won ? 1 : 0, kills, damageDealt, survivalMs);
    }

    @Transactional(readOnly = true)
    public StatsView view(UUID userId) {
        PlayerStats s = stats.findById(userId)
                .orElseThrow(() -> ApiException.notFound("PLAYER_NOT_FOUND", "No such player"));
        return new StatsView(s.getUserId(), s.getMatchesPlayed(), s.getMatchesWon(), s.getTotalKills(),
                s.getTotalDamageDealt(), s.getBestSurvivalMs());
    }
}
