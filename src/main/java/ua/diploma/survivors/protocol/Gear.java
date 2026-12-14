package ua.diploma.survivors.protocol;

/**
 * Предмети магазину (docs/GAME_DESIGN.md, етап 3). Лежать у спільному пакеті, бо про них знають
 * обидва сервери: backend продає й видає у квитку, game server застосовує в бою.
 *
 * <p>Зброя — це варіант основної зброї одного героя з іншим характером, а не «те саме, але
 * сильніше». Амулет підходить усім. Що саме предмет робить — {@code WeaponStats} і
 * {@code PlayerEntity} у game server.
 */
public enum Gear {

    SPEAR(1, Hero.KNIGHT, 800),
    HAMMER(2, Hero.KNIGHT, 800),
    LONGBOW(3, Hero.ARCHER, 800),
    TRIPLE_BOW(4, Hero.ARCHER, 800),
    STORM_STAFF(5, Hero.MAGE, 800),
    SPARK_WAND(6, Hero.MAGE, 800),
    GIANT_AXE(7, Hero.DWARF, 800),
    HATCHETS(8, Hero.DWARF, 800),

    MAGNET_AMULET(32, null, 600),
    MEDIC_AMULET(33, null, 600),
    DRAGON_HEART(34, null, 600),
    GUARDIAN_AMULET(35, null, 600),
    WIND_AMULET(36, null, 600);

    private static final Gear[] VALUES = values();

    /** Код на дроті та у квитку; 0 означає «нічого». Назву в базі тримаємо словом — {@link #name()}. */
    public final int id;
    /** Чия це зброя; {@code null} — амулет. */
    public final Hero hero;
    public final int price;

    Gear(int id, Hero hero, int price) {
        this.id = id;
        this.hero = hero;
        this.price = price;
    }

    public boolean isAmulet() {
        return hero == null;
    }

    public static int idOf(Gear gear) {
        return gear == null ? 0 : gear.id;
    }

    /** @return предмет або {@code null} для коду 0 */
    public static Gear byId(int id) {
        if (id == 0) {
            return null;
        }
        for (Gear gear : VALUES) {
            if (gear.id == id) {
                return gear;
            }
        }
        throw new IllegalArgumentException("unknown gear " + id);
    }
}
