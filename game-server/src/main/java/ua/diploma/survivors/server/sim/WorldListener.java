package ua.diploma.survivors.server.sim;

/**
 * Через цей інтерфейс світ повідомляє про речі, які мають дійти до клієнтів надійно
 * (не в снапшоті, а через RELIABLE). Сам світ про мережу не знає — це робота матчу.
 */
public interface WorldListener {

    WorldListener NONE = new WorldListener() {
    };

    default void onWaveStarted(int wave) {
    }

    /** Гравець отримав рівень: йому треба показати вибір з трьох апгрейдів. */
    default void onLevelUpOffer(int clientIndex, int offerId, int[] upgradeIds) {
    }

    default void onUpgradeApplied(int clientIndex, int upgradeId, int newLevel) {
    }
}
