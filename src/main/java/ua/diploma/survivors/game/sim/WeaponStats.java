package ua.diploma.survivors.game.sim;

import ua.diploma.survivors.protocol.Gear;
import ua.diploma.survivors.protocol.Loadout;

/**
 * Числа зброї в руках конкретного гравця. Механіка лишається від {@link Weapon}, а куплений варіант
 * змінює темп, силу й форму удару. Швидкість снаряда не змінюється: за нею клієнт сам веде
 * снаряд у польоті (режим {@code projectiles: events}).
 *
 * @param pierce    скількох ворогів зачіпає один постріл на першому рівні
 * @param shots     скільки снарядів вилітає разом
 * @param halfArc   половина кута змаху, рад; 0 — зброя не ближнього бою
 * @param knockback на скільки метрів змах відкидає звичайного ворога
 */
public record WeaponStats(float cooldownSeconds, float damage, float reach, int pierce, int shots,
                          float halfArc, float knockback) {

    /** Промінь із таким пробиванням б'є всіх на своєму шляху. */
    private static final int EVERYONE = 100;

    public static WeaponStats of(Weapon weapon) {
        return new WeaponStats(weapon.cooldownSeconds, weapon.damage, weapon.reach, weapon == Weapon.AXE ? 3 : 1, 1,
                weapon == Weapon.SWORD ? Weapon.MELEE_HALF_ARC : 0, Weapon.MELEE_KNOCKBACK);
    }

    /** Основна зброя героя з урахуванням покупки. */
    public static WeaponStats of(Loadout loadout) {
        return loadout.weapon() == null ? of(HeroStats.of(loadout.hero()).weapon()) : of(loadout.weapon());
    }

    static WeaponStats of(Gear weapon) {
        return switch (weapon) {
            // Вузько й далеко: менше ворогів за удар, зате можна не підпускати їх упритул.
            case SPEAR -> melee(0.50f, 14f, 4.2f, 22, 0.8f);
            // Повільно, майже на пів кола, і натовп відлітає.
            case HAMMER -> melee(0.90f, 22f, 2.8f, 85, 3.2f);
            case LONGBOW -> shot(0.75f, 24f, 28f, 2, 1);
            case TRIPLE_BOW -> shot(0.45f, 6f, 14f, 1, 3);
            // Слабший за звичайний промінь, але наскрізь.
            case STORM_STAFF -> shot(0.60f, 14f, 10f, EVERYONE, 1);
            case SPARK_WAND -> shot(0.20f, 9f, 9f, 1, 1);
            case GIANT_AXE -> shot(1.20f, 30f, 7f, 5, 1);
            case HATCHETS -> shot(0.40f, 9f, 11f, 2, 1);
            default -> throw new IllegalArgumentException(weapon + " is not a weapon");
        };
    }

    private static WeaponStats melee(float cooldown, float damage, float reach, int halfArcDegrees, float knockback) {
        return new WeaponStats(cooldown, damage, reach, 1, 1, (float) Math.toRadians(halfArcDegrees), knockback);
    }

    private static WeaponStats shot(float cooldown, float damage, float reach, int pierce, int shots) {
        return new WeaponStats(cooldown, damage, reach, pierce, shots, 0, 0);
    }

    /**
     * Та сама зброя з вузлами дерева прокачки.
     *
     * @param reachBonus частка до дальності
     * @param arcDegrees на скільки градусів ширший змах (лише ближній бій)
     * @param morePierce скількох ворогів ще пробиває
     */
    public WeaponStats withTalents(float reachBonus, float arcDegrees, int morePierce) {
        float arc = halfArc > 0 ? halfArc + (float) Math.toRadians(arcDegrees / 2) : 0;
        return new WeaponStats(cooldownSeconds, damage, reach * (1 + reachBonus), pierce + morePierce, shots,
                arc, knockback);
    }

    /** +25 % за кожен рівень апгрейду. */
    public float damageAt(int level, float might) {
        return damage * (1 + 0.25f * (level - 1)) * might;
    }

    /** Зброя, що пробиває, з кожним рівнем бере ще одного ворога; решта зупиняється на першому. */
    public int pierceAt(int level) {
        return pierce > 1 ? pierce + level - 1 : 1;
    }
}
