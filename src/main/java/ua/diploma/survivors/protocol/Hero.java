package ua.diploma.survivors.protocol;

/**
 * За кого грає гравець. Лежить у спільному пакеті, бо про героя знають усі: backend дає його
 * обрати в лобі, квиток переносить вибір на game server, а той повідомляє решту гравців.
 *
 * <p>Що герой уміє — {@code HeroStats} у game server. Порядок констант — це коди на дроті,
 * тому нових героїв можна лише дописувати в кінець.
 */
public enum Hero {

    KNIGHT,
    ARCHER,
    MAGE,
    DWARF;

    /** Базовий герой: з ним зроблено виміри, тож і боти в експериментах грають ним. */
    public static final Hero DEFAULT = ARCHER;

    private static final Hero[] VALUES = values();

    public int id() {
        return ordinal();
    }

    public static Hero byId(int id) {
        if (id < 0 || id >= VALUES.length) {
            throw new IllegalArgumentException("unknown hero " + id);
        }
        return VALUES[id];
    }
}
