package ua.diploma.survivors.backend.profile;

/**
 * Рівень акаунта (не плутати з рівнем персонажа всередині матчу).
 * З рівня L на L+1 треба 100·L досвіду, тобто разом до рівня L — 50·L·(L−1).
 */
public final class LevelCurve {

    private LevelCurve() {
    }

    public static long experienceFor(int level) {
        return 50L * level * (level - 1);
    }

    public static int levelFor(long experience) {
        int level = 1;
        while (experienceFor(level + 1) <= experience) {
            level++;
        }
        return level;
    }
}
