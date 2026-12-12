package ua.diploma.survivors.backend.match;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.UUID;
import ua.diploma.survivors.backend.match.MatchReport.FinalStatus;
import ua.diploma.survivors.backend.match.MatchReport.ParticipantReport;

/**
 * Учасник матчу. Рядок з'являється разом з матчем, за складом лобі, — тому звіт game server-а
 * може лише заповнити статистику тих, хто тут уже є, і не може додати когось стороннього.
 */
@Entity
@Table(name = "match_participants")
@IdClass(ParticipantEntity.Key.class)
class ParticipantEntity {

    record Key(UUID matchId, UUID userId) implements Serializable {
    }

    @Id
    private UUID matchId;
    @Id
    private UUID userId;
    private short slotIndex;
    private int kills;
    private long damageDealt;
    private long damageReceived;
    private int experienceGained;
    private long survivalTimeMs;
    @Enumerated(EnumType.STRING)
    private FinalStatus finalStatus = FinalStatus.UNKNOWN;

    protected ParticipantEntity() {
    }

    ParticipantEntity(UUID matchId, UUID userId, int slotIndex) {
        this.matchId = matchId;
        this.userId = userId;
        this.slotIndex = (short) slotIndex;
    }

    void apply(ParticipantReport report) {
        kills = report.kills();
        damageDealt = report.damageDealt();
        damageReceived = report.damageReceived();
        experienceGained = report.experienceGained();
        survivalTimeMs = report.survivalTimeMs();
        finalStatus = report.finalStatus();
    }

    /** Той самий вміст у формі звіту — щоб розпізнати повторно надісланий звіт. */
    ParticipantReport toReport() {
        return new ParticipantReport(userId, kills, damageDealt, damageReceived, experienceGained,
                survivalTimeMs, finalStatus);
    }

    UUID getUserId() {
        return userId;
    }

    int getSlotIndex() {
        return slotIndex;
    }

    FinalStatus getFinalStatus() {
        return finalStatus;
    }
}
