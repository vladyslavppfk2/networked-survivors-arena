package ua.diploma.survivors.backend.profile;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.diploma.survivors.backend.common.ApiException;
import ua.diploma.survivors.backend.stats.StatsService;

@Service
public class ProfileService {

    private final ProfileRepository profiles;
    private final StatsService stats;
    private final Clock clock;

    ProfileService(ProfileRepository profiles, StatsService stats, Clock clock) {
        this.profiles = profiles;
        this.stats = stats;
        this.clock = clock;
    }

    /** @param nextLevelExperience скільки всього досвіду треба для наступного рівня — для смужки прогресу */
    public record ProfileView(UUID userId, String displayName, int level, long experience,
                              long nextLevelExperience, List<String> unlocks) {
    }

    /** Порожній профіль і статистика нового гравця — у тій самій транзакції, що й сам користувач. */
    @Transactional
    public void create(UUID userId, String displayName) {
        profiles.saveAndFlush(new PlayerProfile(userId, displayName.strip(), clock.instant()));
        profiles.unlockUpTo(userId, 1);
        stats.create(userId);
    }

    @Transactional(readOnly = true)
    public ProfileView view(UUID userId) {
        return toView(find(userId));
    }

    @Transactional(readOnly = true)
    public String displayName(UUID userId) {
        return find(userId).getDisplayName();
    }

    @Transactional
    public ProfileView rename(UUID userId, String displayName) {
        PlayerProfile profile = profiles.findForUpdate(userId).orElseThrow(ProfileService::unknown);
        profile.rename(displayName.strip(), clock.instant());
        return toView(profile);
    }

    /** Нараховує досвід і відкриває нове за рівнем. Рядок профілю лишається заблокованим до кінця транзакції. */
    @Transactional
    public void addExperience(UUID userId, int amount) {
        PlayerProfile profile = profiles.findForUpdate(userId).orElseThrow(ProfileService::unknown);
        int before = profile.getLevel();
        profile.addExperience(amount, clock.instant());
        if (profile.getLevel() > before) {
            profiles.unlockUpTo(userId, profile.getLevel());
        }
    }

    private PlayerProfile find(UUID userId) {
        return profiles.findById(userId).orElseThrow(ProfileService::unknown);
    }

    private ProfileView toView(PlayerProfile p) {
        return new ProfileView(p.getUserId(), p.getDisplayName(), p.getLevel(), p.getExperience(),
                LevelCurve.experienceFor(p.getLevel() + 1), profiles.unlocks(p.getUserId()));
    }

    private static ApiException unknown() {
        return ApiException.notFound("PLAYER_NOT_FOUND", "No such player");
    }
}
