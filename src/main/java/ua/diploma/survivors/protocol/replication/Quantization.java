package ua.diploma.survivors.protocol.replication;

/**
 * Квантизація полів снапшота (NETWORK_PROTOCOL.md §5.4): дробове значення перетворюється
 * на ціле з фіксованим кроком і вкладається в менше біт, ніж float32.
 *
 * <p>Ціна — похибка в половину кроку. Для позиції з кроком 1/64 м це менше сантиметра,
 * а економія — половина біт (16 замість 32 на координату). Кути й частка HP взагалі потрібні
 * клієнту лише для малювання, тож тут їх можна різати ще сильніше.
 *
 * <p>Усі перетворення детерміновані і однакові на сервері та клієнті: сервер порівнює між
 * снапшотами саме квантовані значення, тож похибка не накопичується, а дельта «0» означає,
 * що клієнт уже має точно те саме число.
 */
public final class Quantization {

    /** Позиція: 16 біт, крок 1/64 м, діапазон ±512 м — з великим запасом для арени 100 × 100 м. */
    public static final int POSITION_BITS = 16;
    public static final float POSITION_STEPS_PER_METER = 64f;
    private static final int POSITION_OFFSET = 1 << (POSITION_BITS - 1);
    private static final int POSITION_MAX = (1 << POSITION_BITS) - 1;

    /** Швидкість: 11 біт, крок 1/32 м/с, діапазон ±32 м/с. */
    public static final int VELOCITY_BITS = 11;
    private static final float VELOCITY_STEPS = 32f;
    private static final int VELOCITY_OFFSET = 1 << (VELOCITY_BITS - 1);
    private static final int VELOCITY_MAX = (1 << VELOCITY_BITS) - 1;

    /** Напрямок ворога — 6 біт (5,6°): спрайт однаково повернеться в одну з восьми сторін. */
    public static final int ENEMY_HEADING_BITS = 6;
    /** Снаряд летить швидко і по прямій, тож напрямок треба точніше — 8 біт (1,4°). */
    public static final int PROJECTILE_HEADING_BITS = 8;
    /** Смужка HP над ворогом: 32 поділки більш ніж досить. */
    public static final int HEALTH_FRACTION_BITS = 5;

    private static final double TWO_PI = 2 * Math.PI;

    private Quantization() {
    }

    public static int quantizePosition(float meters) {
        int q = Math.round(meters * POSITION_STEPS_PER_METER) + POSITION_OFFSET;
        return Math.clamp(q, 0, POSITION_MAX);
    }

    public static float dequantizePosition(int q) {
        return (q - POSITION_OFFSET) / POSITION_STEPS_PER_METER;
    }

    /** Найближче значення, яке переживе квантизацію без змін. */
    public static float snapPosition(float meters) {
        return dequantizePosition(quantizePosition(meters));
    }

    public static int quantizeVelocity(float metersPerSecond) {
        int q = Math.round(metersPerSecond * VELOCITY_STEPS) + VELOCITY_OFFSET;
        return Math.clamp(q, 0, VELOCITY_MAX);
    }

    public static float dequantizeVelocity(int q) {
        return (q - VELOCITY_OFFSET) / VELOCITY_STEPS;
    }

    /** Кут у радіанах (будь-який, навіть від'ємний) → 0 .. 2^bits − 1. */
    public static int quantizeAngle(float radians, int bits) {
        int steps = 1 << bits;
        return Math.floorMod((int) Math.round(radians / TWO_PI * steps), steps);
    }

    /** Повертає кут у діапазоні [0, 2π). */
    public static float dequantizeAngle(int q, int bits) {
        return (float) (q * TWO_PI / (1 << bits));
    }

    public static float snapAngle(float radians, int bits) {
        return dequantizeAngle(quantizeAngle(radians, bits), bits);
    }

    /** Частка 0..1 → 0 .. 2^bits − 1 (обидва кінці представлені точно). */
    public static int quantizeFraction(float fraction, int bits) {
        return Math.round(Math.clamp(fraction, 0f, 1f) * ((1 << bits) - 1));
    }

    public static float dequantizeFraction(int q, int bits) {
        return q / (float) ((1 << bits) - 1);
    }
}
