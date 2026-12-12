package ua.diploma.survivors.backend.player;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface StatsRepository extends JpaRepository<PlayerStats, UUID> {

    /** Додаємо одним UPDATE, а не «прочитав — змінив — записав»: так паралельні матчі нічого не загублять. */
    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query("""
            update PlayerStats s set
                s.matchesPlayed = s.matchesPlayed + 1,
                s.matchesWon = s.matchesWon + :won,
                s.totalKills = s.totalKills + :kills,
                s.totalDamageDealt = s.totalDamageDealt + :damage,
                s.bestSurvivalMs = greatest(s.bestSurvivalMs, :survivalMs)
            where s.userId = :userId""")
    int addMatch(UUID userId, int won, int kills, long damage, long survivalMs);
}
