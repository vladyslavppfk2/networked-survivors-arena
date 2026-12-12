package ua.diploma.survivors.backend.match;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "matches")
class MatchEntity {

    @Id
    private UUID id;
    @Enumerated(EnumType.STRING)
    private MatchStatus status = MatchStatus.ALLOCATED;
    private String difficulty = "NORMAL";
    private String serverVersion;
    private short protocolVersion;
    private Instant createdAt;
    private Instant startedAt;
    private Instant finishedAt;
    private Long durationMs;

    protected MatchEntity() {
    }

    MatchEntity(UUID id, String serverVersion, int protocolVersion, Instant createdAt) {
        this.id = id;
        this.serverVersion = serverVersion;
        this.protocolVersion = (short) protocolVersion;
        this.createdAt = createdAt;
    }

    boolean isOpen() {
        return status == MatchStatus.ALLOCATED || status == MatchStatus.RUNNING;
    }

    void started(Instant now) {
        status = MatchStatus.RUNNING;
        startedAt = now;
    }

    void closed(MatchStatus finalStatus, Instant now, Long duration) {
        status = finalStatus;
        finishedAt = now;
        durationMs = duration;
    }

    UUID getId() {
        return id;
    }

    MatchStatus getStatus() {
        return status;
    }

    String getDifficulty() {
        return difficulty;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    Instant getStartedAt() {
        return startedAt;
    }

    Instant getFinishedAt() {
        return finishedAt;
    }
}
