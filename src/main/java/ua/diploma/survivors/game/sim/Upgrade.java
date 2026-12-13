package ua.diploma.survivors.game.sim;

/**
 * Каталог апгрейдів. {@link #id} — це те, що їде в {@code LEVEL_UP_OFFER}/{@code UPGRADE_APPLIED},
 * і клієнт має мати таку саму таблицю (назви, іконки, а для MOVE_SPEED — і формулу швидкості:
 * від неї залежить prediction).
 *
 * <p>Діапазони id: 1–15 зброя, 16–31 характеристики, 32+ разові ефекти.
 */
public enum Upgrade {

    BOLT(1, Weapon.BOLT, Weapon.MAX_LEVEL),
    LASER(2, Weapon.LASER, Weapon.MAX_LEVEL),
    NOVA(3, Weapon.NOVA, Weapon.MAX_LEVEL),
    AURA(4, Weapon.AURA, Weapon.MAX_LEVEL),
    SWORD(5, Weapon.SWORD, Weapon.MAX_LEVEL),
    AXE(6, Weapon.AXE, Weapon.MAX_LEVEL),

    /** +20 до максимального HP (і стільки ж лікує одразу). */
    MAX_HP(16, null, 5),
    /** +8 % швидкості руху за рівень. */
    MOVE_SPEED(17, null, 5),
    /** +10 % шкоди всієї зброї за рівень. */
    MIGHT(18, null, 5),
    /** −8 % часу перезарядки всієї зброї за рівень. */
    HASTE(19, null, 5),
    /** +0,75 м до радіуса збирання кристалів за рівень. */
    MAGNET(20, null, 5),

    /** Лікує 30 HP. Пропонується, коли всі інші апгрейди вже взято на максимум. */
    HEAL(32, null, Integer.MAX_VALUE);

    private static final Upgrade[] VALUES = values();

    public final int id;
    /** Яку зброю дає або покращує; null — це не зброя. */
    public final Weapon weapon;
    public final int maxLevel;

    Upgrade(int id, Weapon weapon, int maxLevel) {
        this.id = id;
        this.weapon = weapon;
        this.maxLevel = maxLevel;
    }

    public static Upgrade byId(int id) {
        for (Upgrade upgrade : VALUES) {
            if (upgrade.id == id) {
                return upgrade;
            }
        }
        throw new IllegalArgumentException("unknown upgrade id " + id);
    }

    public static Upgrade forWeapon(Weapon weapon) {
        for (Upgrade upgrade : VALUES) {
            if (upgrade.weapon == weapon) {
                return upgrade;
            }
        }
        throw new IllegalArgumentException("no upgrade for " + weapon);
    }
}
