package ua.diploma.survivors.backend.profile;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "player_profiles")
public class PlayerProfile {

    @Id
    private UUID userId;
    private String displayName;
    private long experience;
    private int level = 1;
    private Instant updatedAt;

    protected PlayerProfile() {
    }

    PlayerProfile(UUID userId, String displayName, Instant now) {
        this.userId = userId;
        this.displayName = displayName;
        this.updatedAt = now;
    }

    void rename(String name, Instant now) {
        displayName = name;
        updatedAt = now;
    }

    void addExperience(long amount, Instant now) {
        experience += amount;
        level = LevelCurve.levelFor(experience);
        updatedAt = now;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public long getExperience() {
        return experience;
    }

    public int getLevel() {
        return level;
    }
}
