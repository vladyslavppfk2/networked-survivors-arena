package ua.diploma.survivors.protocol.replication;

/**
 * Як закодовані снапшоти цього з'єднання. Сервер повідомляє це один раз —
 * прапорцями {@code replicationFlags} у CONNECT_ACCEPT (NETWORK_PROTOCOL.md §3.2).
 *
 * <p>Тут лише те, що змінює <i>розбір</i> пакета. Delta, interest management і пріоритети
 * формат не змінюють: снапшот сам каже, від якого baseline він закодований, а які сутності
 * в нього потрапили — це вже рішення сервера.
 *
 * @param quantized        дробові поля квантовані (§5.4), інакше — float32
 * @param projectileEvents снаряди приходять подіями PROJECTILE_SPAWN/DESPAWN, секції снарядів немає
 */
public record SnapshotFormat(boolean quantized, boolean projectileEvents) {

    public static final int FLAG_QUANTIZATION = 1;
    public static final int FLAG_DELTA = 1 << 1;
    public static final int FLAG_INTEREST = 1 << 2;
    public static final int FLAG_PROJECTILE_EVENTS = 1 << 3;
    public static final int FLAG_LAG_COMPENSATION = 1 << 4;
    public static final int FLAG_PRIORITY = 1 << 5;

    /** Базова лінія експериментів: усе у float32, снаряди — станом. */
    public static final SnapshotFormat RAW = new SnapshotFormat(false, false);

    public static SnapshotFormat fromFlags(int replicationFlags) {
        return new SnapshotFormat((replicationFlags & FLAG_QUANTIZATION) != 0,
                (replicationFlags & FLAG_PROJECTILE_EVENTS) != 0);
    }
}
