package ua.diploma.survivors.backend.hero;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.diploma.survivors.backend.common.ApiException;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Talents;

/**
 * Досвід кожного героя і його дерево прокачки (docs/GAME_DESIGN.md, етап 4).
 *
 * <p>Досвід героя окремий від досвіду акаунта: зіграв лицарем — росте лицар. Рівень рахується
 * з досвіду щоразу ({@link Talents#level}), тож зберігати його окремо й стежити за збігом не треба.
 */
@Service
public class HeroService {

    private final JdbcClient db;

    HeroService(JdbcClient db) {
        this.db = db;
    }

    /**
     * @param levelExperience     скільки досвіду треба для поточного рівня
     * @param nextLevelExperience для наступного; {@code null} — рівень найвищий
     */
    public record HeroView(Hero hero, int level, long experience, long levelExperience, Long nextLevelExperience,
                           int points, int spent, int talents) {
    }

    public record HeroesView(int maxLevel, List<HeroView> heroes) {
    }

    @Transactional(readOnly = true)
    public HeroesView view(UUID userId) {
        Map<String, long[]> rows = db.sql("select hero, experience, talents from hero_progress where user_id = ?")
                .param(userId)
                .query((row, n) -> Map.entry(row.getString("hero"), new long[]{row.getLong("experience"), row.getInt("talents")}))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        List<HeroView> heroes = Arrays.stream(Hero.values()).map(hero -> {
            long[] row = rows.getOrDefault(hero.name(), new long[2]);
            int level = Talents.level(row[0]);
            int talents = (int) row[1];
            return new HeroView(hero, level, row[0], Talents.experienceFor(level),
                    level < Talents.MAX_LEVEL ? Talents.experienceFor(level + 1) : null,
                    Talents.points(level), Talents.spent(talents), talents);
        }).toList();
        return new HeroesView(Talents.MAX_LEVEL, heroes);
    }

    /**
     * Нове дерево цілком: клієнт надсилає всю маску, а не «додати вузол». Так скидання —
     * це просто 0, а повторний запит нічого не зіпсує.
     */
    @Transactional
    public HeroesView setTalents(UUID userId, Hero hero, int talents) {
        long experience = db.sql("select experience from hero_progress where user_id = ? and hero = ? for update")
                .params(userId, hero.name()).query(Long.class).optional().orElse(0L);
        String problem = Talents.problem(talents, Talents.level(experience));
        if (problem != null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_TALENTS", problem);
        }
        db.sql("""
                insert into hero_progress (user_id, hero, talents) values (?, ?, ?)
                on conflict (user_id, hero) do update set talents = excluded.talents""")
                .params(userId, hero.name(), talents).update();
        return view(userId);
    }

    /** Викликається в тій самій транзакції, що й прийом звіту про матч. */
    @Transactional
    public void addExperience(UUID userId, Hero hero, int amount) {
        if (amount <= 0) {
            return;
        }
        db.sql("""
                insert into hero_progress (user_id, hero, experience) values (?, ?, ?)
                on conflict (user_id, hero) do update set experience = hero_progress.experience + excluded.experience""")
                .params(userId, hero.name(), amount).update();
    }

    /** Дерево, з яким герой іде в матч. */
    @Transactional(readOnly = true)
    public int talents(UUID userId, Hero hero) {
        return db.sql("select talents from hero_progress where user_id = ? and hero = ?")
                .params(userId, hero.name()).query(Integer.class).optional().orElse(0);
    }
}
