package ua.diploma.survivors.backend.match;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import ua.diploma.survivors.backend.match.MatchReport.FinalStatus;
import ua.diploma.survivors.backend.match.MatchReport.Outcome;
import ua.diploma.survivors.backend.match.MatchReport.ParticipantReport;

/**
 * Перевірка звіту на внутрішню узгодженість (BACKEND_API.md §5).
 *
 * <p>Game server — довірена сторона, тож це не захист від шахрая-гравця, а запобіжник:
 * помилка в коді сервера чи чужий звіт не повинні назавжди зіпсувати статистику.
 */
final class MatchReportValidator {

    /** Запас на розбіжність годинників і час доставки звіту. */
    private static final Duration CLOCK_TOLERANCE = Duration.ofSeconds(10);

    /**
     * Із запасом: на останній, десятій хвилі сім сундуків дають 490. Обмеження лише для того, щоб
     * помилка на сервері не роздала мільйони.
     */
    private static final int MAX_CHEST_GOLD_PER_WAVE = 1000;

    private final int maxDamagePerSecond;

    MatchReportValidator(int maxDamagePerSecond) {
        this.maxDamagePerSecond = maxDamagePerSecond;
    }

    /** @return опис першої знайденої проблеми або порожньо, якщо звіт правдоподібний */
    Optional<String> findProblem(MatchReport report, Set<UUID> roster, Instant createdAt, Instant now) {
        // Матч могли перервати ще до першого тіку бою — тоді нульова тривалість законна.
        if (report.durationMs() == 0 && report.outcome() != Outcome.ABORTED) {
            return Optional.of("duration is zero");
        }
        if (report.durationMs() > Duration.between(createdAt, now).plus(CLOCK_TOLERANCE).toMillis()) {
            return Optional.of("duration exceeds the time since the match was created");
        }
        if (report.totalEnemiesKilled() > report.totalEnemiesSpawned()) {
            return Optional.of("more enemies killed than spawned");
        }
        if (report.chestGold() > (long) MAX_CHEST_GOLD_PER_WAVE * report.wavesReached()) {
            return Optional.of("implausible amount of gold from chests");
        }
        if (report.participants().isEmpty()) {
            return Optional.of("no participants");
        }

        Set<UUID> seen = new HashSet<>();
        long kills = 0;
        for (ParticipantReport p : report.participants()) {
            if (!roster.contains(p.userId())) {
                return Optional.of("participant " + p.userId() + " is not in the roster");
            }
            if (!seen.add(p.userId())) {
                return Optional.of("participant " + p.userId() + " is listed twice");
            }
            if (p.finalStatus() == FinalStatus.UNKNOWN) {
                return Optional.of("participant " + p.userId() + " has no final status");
            }
            if (p.survivalTimeMs() > report.durationMs()) {
                return Optional.of("participant " + p.userId() + " survived longer than the match lasted");
            }
            // Рахуємо в double: damageDealt — довільний long, ціле множення могло б переповнитись.
            double seconds = Math.max(1, p.survivalTimeMs() / 1000.0);
            if (p.damageDealt() > seconds * maxDamagePerSecond) {
                return Optional.of("participant " + p.userId() + " dealt implausible damage");
            }
            kills += p.kills();
        }
        if (kills > report.totalEnemiesKilled()) {
            return Optional.of("players have more kills than enemies were killed");
        }
        return Optional.empty();
    }
}
