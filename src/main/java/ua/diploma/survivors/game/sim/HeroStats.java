package ua.diploma.survivors.game.sim;

import ua.diploma.survivors.protocol.Hero;

/**
 * Чим герої відрізняються в бою (docs/GAME_DESIGN.md, етап 1). Лучниця — точка відліку:
 * решта героїв збалансовані відносно неї.
 *
 * @param weapon    основна зброя; вона своя в кожного, і апгрейди чужої не пропонуються
 * @param maxHp     без апгрейдів
 * @param moveSpeed м/с без апгрейдів; клієнт отримує це число від сервера, бо на ньому тримається prediction
 */
public record HeroStats(Weapon weapon, int maxHp, float moveSpeed) {

    private static final HeroStats KNIGHT = new HeroStats(Weapon.SWORD, 180, 5.8f);
    private static final HeroStats ARCHER = new HeroStats(Weapon.BOLT, 100, PlayerMovement.SPEED);
    private static final HeroStats MAGE = new HeroStats(Weapon.LASER, 80, PlayerMovement.SPEED);
    private static final HeroStats DWARF = new HeroStats(Weapon.AXE, 120, 5.6f);

    public static HeroStats of(Hero hero) {
        return switch (hero) {
            case KNIGHT -> KNIGHT;
            case ARCHER -> ARCHER;
            case MAGE -> MAGE;
            case DWARF -> DWARF;
        };
    }
}
