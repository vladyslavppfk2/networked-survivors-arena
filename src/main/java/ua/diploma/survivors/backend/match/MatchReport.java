package ua.diploma.survivors.backend.match;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * Звіт game server-а про завершений матч. Анотації відсіюють відверто биті дані (400),
 * а правдоподібність і відповідність складу перевіряє {@link MatchReportValidator} (422).
 */
public record MatchReport(
        @NotNull Outcome outcome,
        @Min(0) int wavesReached,
        @Min(0) long durationMs,
        @Min(0) int totalEnemiesKilled,
        @Min(0) int totalEnemiesSpawned,
        @Min(0) int chestGold,
        @NotNull @Size(max = 4) List<@NotNull @Valid ParticipantReport> participants) {

    public enum Outcome { VICTORY, DEFEAT, ABORTED }

    /** UNKNOWN — учасник був у лобі, але на сервер так і не зайшов; у звіті такого не буває. */
    public enum FinalStatus { SURVIVED, DIED, DISCONNECTED, UNKNOWN }

    public record ParticipantReport(
            @NotNull UUID userId,
            @Min(0) int kills,
            @Min(0) long damageDealt,
            @Min(0) long damageReceived,
            @Min(0) int experienceGained,
            @Min(0) long survivalTimeMs,
            @NotNull FinalStatus finalStatus) {
    }
}
