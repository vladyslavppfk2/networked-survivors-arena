package ua.diploma.survivors.protocol;

/**
 * З чим гравець іде в матч: герой і його спорядження.
 *
 * @param weapon  куплена зброя цього героя або {@code null} — звичайна
 * @param amulet  амулет або {@code null}
 * @param talents відкриті вузли дерева прокачки ({@link Talents}); 0 — нічого
 */
public record Loadout(Hero hero, Gear weapon, Gear amulet, int talents) {

    public Loadout {
        if (!Talents.connected(talents)) {
            throw new IllegalArgumentException("talents " + Integer.toBinaryString(talents) + " are not a valid tree");
        }
        if (weapon != null && weapon.hero != hero) {
            throw new IllegalArgumentException(weapon + " is not a weapon of " + hero);
        }
        if (amulet != null && !amulet.isAmulet()) {
            throw new IllegalArgumentException(amulet + " is not an amulet");
        }
    }

    public Loadout(Hero hero, Gear weapon, Gear amulet) {
        this(hero, weapon, amulet, 0);
    }

    public Loadout withTalents(int mask) {
        return new Loadout(hero, weapon, amulet, mask);
    }

    public boolean has(int talent) {
        return (talents & (1 << talent)) != 0;
    }

    /** Герой без покупок. Так грають і боти в експериментах. */
    public static Loadout basic(Hero hero) {
        return new Loadout(hero, null, null);
    }

    /** @throws IllegalArgumentException якщо коди невідомі або предмети не підходять герою */
    public static Loadout byIds(int hero, int weapon, int amulet, int talents) {
        return new Loadout(Hero.byId(hero), Gear.byId(weapon), Gear.byId(amulet), talents);
    }
}
