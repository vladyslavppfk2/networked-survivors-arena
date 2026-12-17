package ua.diploma.survivors.protocol;

import java.util.EnumMap;
import java.util.Map;

/**
 * Дерево прокачки героя (docs/GAME_DESIGN.md, етап 4). Лежить у спільному пакеті, бо про нього
 * знають обидва сервери: backend перевіряє, чи вистачає очок, game server застосовує вузли в бою.
 *
 * <p>У кожного героя 3 гілки по 5 вузлів: чотири звичайні по одному очку й особливий у кінці
 * за два. Гілка коштує 6 очок, а рівень героя дає щонайбільше {@link #MAX_LEVEL} − 1 = 12, тобто
 * дві гілки з трьох — вибір справжній. Взяти вузол можна, лише коли взято попередній у тій самій гілці.
 *
 * <p>Відкриті вузли — це бітова маска: біт {@code гілка * 5 + номер}. У квиток вона йде двома байтами.
 */
public final class Talents {

    public static final int BRANCHES = 3;
    public static final int PER_BRANCH = 5;
    public static final int COUNT = BRANCHES * PER_BRANCH;
    public static final int MAX_LEVEL = 13;
    /** Скільки досвіду героя треба, щоб перейти з рівня n на n + 1: n × це число. */
    public static final int EXPERIENCE_STEP = 300;

    /** Що дає вузол. Значення — частка (0,08 = +8 %), метри, градуси або штуки, як написано біля кожного. */
    public enum Effect {
        /** +частка до шкоди всієї зброї */
        DAMAGE,
        /** +градусів до кута змаху (лише ближній бій) */
        ARC,
        /** +частка до дальності основної зброї */
        REACH,
        /** +частка до шансу критичного удару */
        CRIT,
        /** основна зброя пробиває ще стількох ворогів */
        PIERCE,
        /** −частка від перезарядки всієї зброї */
        COOLDOWN,
        /** +частка до максимального здоров'я */
        MAX_HP,
        /** −частка від шкоди дотиком ворога */
        ARMOR,
        /** +частка до швидкості бігу */
        MOVE_SPEED,
        /** +метрів до радіуса підбору кристалів */
        PICKUP,
        /** +частка до швидкості, з якою гравець піднімає товаришів */
        REVIVE,
        /** на початку кожної хвилі повертає таку частку здоров'я */
        WAVE_HEAL,
        /** особливий: кожен n-й удар основною зброєю б'є вдвічі сильніше (значення — n) */
        HEAVY_BLOW,
        /** особливий: раз на хвилю смертельний удар лишає стільки здоров'я замість падіння */
        SECOND_WIND,
        /** особливий: усі живі гравці в радіусі 5 м, разом із самим собою, б'ють сильніше на цю частку */
        RALLY
    }

    public record Node(Effect effect, float value) {
    }

    private static final Map<Hero, Node[]> TREES = new EnumMap<>(Hero.class);

    static {
        // Гілки йдуть у тому самому порядку для всіх: напад, захист, підтримка.
        TREES.put(Hero.KNIGHT, new Node[]{
                n(Effect.DAMAGE, 0.08f), n(Effect.ARC, 20), n(Effect.DAMAGE, 0.08f), n(Effect.REACH, 0.10f), n(Effect.HEAVY_BLOW, 4),
                n(Effect.MAX_HP, 0.10f), n(Effect.ARMOR, 0.10f), n(Effect.MAX_HP, 0.10f), n(Effect.ARMOR, 0.10f), n(Effect.SECOND_WIND, 0.3f),
                n(Effect.REVIVE, 0.5f), n(Effect.MOVE_SPEED, 0.05f), n(Effect.PICKUP, 0.5f), n(Effect.WAVE_HEAL, 0.10f), n(Effect.RALLY, 0.10f)});
        TREES.put(Hero.ARCHER, new Node[]{
                n(Effect.DAMAGE, 0.08f), n(Effect.CRIT, 0.05f), n(Effect.DAMAGE, 0.08f), n(Effect.PIERCE, 1), n(Effect.HEAVY_BLOW, 4),
                n(Effect.MOVE_SPEED, 0.05f), n(Effect.MAX_HP, 0.10f), n(Effect.MOVE_SPEED, 0.05f), n(Effect.ARMOR, 0.10f), n(Effect.SECOND_WIND, 0.3f),
                n(Effect.PICKUP, 0.5f), n(Effect.COOLDOWN, 0.06f), n(Effect.REVIVE, 0.5f), n(Effect.COOLDOWN, 0.06f), n(Effect.RALLY, 0.10f)});
        TREES.put(Hero.MAGE, new Node[]{
                n(Effect.DAMAGE, 0.08f), n(Effect.REACH, 0.10f), n(Effect.DAMAGE, 0.08f), n(Effect.CRIT, 0.05f), n(Effect.HEAVY_BLOW, 4),
                n(Effect.MAX_HP, 0.10f), n(Effect.ARMOR, 0.10f), n(Effect.MAX_HP, 0.10f), n(Effect.ARMOR, 0.10f), n(Effect.SECOND_WIND, 0.3f),
                n(Effect.COOLDOWN, 0.06f), n(Effect.PICKUP, 0.5f), n(Effect.COOLDOWN, 0.06f), n(Effect.REVIVE, 0.5f), n(Effect.RALLY, 0.10f)});
        TREES.put(Hero.DWARF, new Node[]{
                n(Effect.DAMAGE, 0.08f), n(Effect.PIERCE, 1), n(Effect.DAMAGE, 0.08f), n(Effect.REACH, 0.10f), n(Effect.HEAVY_BLOW, 4),
                n(Effect.MAX_HP, 0.10f), n(Effect.ARMOR, 0.10f), n(Effect.MAX_HP, 0.10f), n(Effect.WAVE_HEAL, 0.10f), n(Effect.SECOND_WIND, 0.3f),
                n(Effect.COOLDOWN, 0.06f), n(Effect.MOVE_SPEED, 0.05f), n(Effect.PICKUP, 0.5f), n(Effect.REVIVE, 0.5f), n(Effect.RALLY, 0.10f)});
    }

    private Talents() {
    }

    private static Node n(Effect effect, float value) {
        return new Node(effect, value);
    }

    public static Node node(Hero hero, int index) {
        return TREES.get(hero)[index];
    }

    public static int cost(int index) {
        return index % PER_BRANCH == PER_BRANCH - 1 ? 2 : 1;
    }

    public static int spent(int mask) {
        int total = 0;
        for (int i = 0; i < COUNT; i++) {
            if ((mask & (1 << i)) != 0) {
                total += cost(i);
            }
        }
        return total;
    }

    /** Очок на рівні героя: перший рівень — нуль, далі по одному. */
    public static int points(int level) {
        return level - 1;
    }

    /** Скільки досвіду героя треба мати, щоб бути на рівні {@code level}. */
    public static long experienceFor(int level) {
        long n = level - 1L;
        return EXPERIENCE_STEP * n * (n + 1) / 2;
    }

    public static int level(long experience) {
        int level = 1;
        while (level < MAX_LEVEL && experience >= experienceFor(level + 1)) {
            level++;
        }
        return level;
    }

    /** Чи кожен узятий вузол має взятого попередника. Очок не перевіряє — це справа backend-а. */
    public static boolean connected(int mask) {
        if ((mask & ~((1 << COUNT) - 1)) != 0) {
            return false;
        }
        for (int i = 0; i < COUNT; i++) {
            boolean taken = (mask & (1 << i)) != 0;
            if (taken && i % PER_BRANCH > 0 && (mask & (1 << (i - 1))) == 0) {
                return false;
            }
        }
        return true;
    }

    /** @return що не так із вибором або {@code null}, якщо все гаразд */
    public static String problem(int mask, int level) {
        if (!connected(mask)) {
            return "every talent needs the previous one in its branch";
        }
        if (spent(mask) > points(level)) {
            return "not enough points: need " + spent(mask) + ", have " + points(level);
        }
        return null;
    }
}
