package ua.diploma.survivors.protocol;

/**
 * З чим гравець іде в матч: герой і його спорядження.
 *
 * @param weapon куплена зброя цього героя або {@code null} — звичайна
 * @param amulet амулет або {@code null}
 */
public record Loadout(Hero hero, Gear weapon, Gear amulet) {

    public Loadout {
        if (weapon != null && weapon.hero != hero) {
            throw new IllegalArgumentException(weapon + " is not a weapon of " + hero);
        }
        if (amulet != null && !amulet.isAmulet()) {
            throw new IllegalArgumentException(amulet + " is not an amulet");
        }
    }

    /** Герой без покупок. Так грають і боти в експериментах. */
    public static Loadout basic(Hero hero) {
        return new Loadout(hero, null, null);
    }

    /** @throws IllegalArgumentException якщо коди невідомі або предмети не підходять герою */
    public static Loadout byIds(int hero, int weapon, int amulet) {
        return new Loadout(Hero.byId(hero), Gear.byId(weapon), Gear.byId(amulet));
    }
}
