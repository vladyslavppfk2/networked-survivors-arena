package ua.diploma.survivors.protocol.replication;

/**
 * Схеми полів сутностей, які реплікуються записами з baseline (§5.3–5.4): вороги, снаряди, кристали.
 *
 * <p>Кожна сутність на дроті — це слот, покоління, «тег» (архетип або цінність кристала, 4 біти,
 * передається лише при появі) і кілька полів. Значення полів зберігаються у вигляді «дротових»
 * цілих: квантованих, якщо формат квантований, або сирих бітів float32. Завдяки цьому
 * порівняння «змінилось чи ні» — це просто порівняння двох int, однакове для всіх режимів.
 *
 * <p>Гравців тут немає: їх щонайбільше четверо, і вони йдуть у кожному снапшоті повністю
 * (див. {@link SnapshotCodec}).
 */
public enum EntityKind {

    ENEMY(Quantization.ENEMY_HEADING_BITS, FieldType.POSITION, FieldType.POSITION, FieldType.HEADING, FieldType.HEALTH),
    PROJECTILE(Quantization.PROJECTILE_HEADING_BITS, FieldType.POSITION, FieldType.POSITION, FieldType.HEADING),
    PICKUP(0, FieldType.POSITION, FieldType.POSITION);

    public static final int GENERATION_BITS = 6;
    public static final int TAG_BITS = 4;

    public static final int FIELD_X = 0;
    public static final int FIELD_Y = 1;
    public static final int FIELD_HEADING = 2;
    public static final int FIELD_HEALTH = 3;

    /** Частка HP без квантизації — 16 біт, як і до Phase 6. */
    private static final int RAW_HEALTH_BITS = 16;

    enum FieldType { POSITION, HEADING, HEALTH }

    private final FieldType[] fields;
    private final int headingBits;

    EntityKind(int headingBits, FieldType... fields) {
        this.headingBits = headingBits;
        this.fields = fields;
    }

    public int fieldCount() {
        return fields.length;
    }

    public boolean isPosition(int field) {
        return fields[field] == FieldType.POSITION;
    }

    public int fieldBits(int field, SnapshotFormat format) {
        return switch (fields[field]) {
            case POSITION -> format.quantized() ? Quantization.POSITION_BITS : 32;
            case HEADING -> format.quantized() ? headingBits : 32;
            case HEALTH -> format.quantized() ? Quantization.HEALTH_FRACTION_BITS : RAW_HEALTH_BITS;
        };
    }

    /** Значення з симуляції → дротове ціле. */
    public int toWire(int field, float value, SnapshotFormat format) {
        return switch (fields[field]) {
            case POSITION -> format.quantized() ? Quantization.quantizePosition(value) : Float.floatToRawIntBits(value);
            case HEADING -> format.quantized()
                    ? Quantization.quantizeAngle(value, headingBits) : Float.floatToRawIntBits(value);
            case HEALTH -> Quantization.quantizeFraction(value,
                    format.quantized() ? Quantization.HEALTH_FRACTION_BITS : RAW_HEALTH_BITS);
        };
    }

    /** Дротове ціле → значення для клієнта. */
    public float fromWire(int field, int wire, SnapshotFormat format) {
        return switch (fields[field]) {
            case POSITION -> format.quantized() ? Quantization.dequantizePosition(wire) : Float.intBitsToFloat(wire);
            case HEADING -> format.quantized()
                    ? Quantization.dequantizeAngle(wire, headingBits) : Float.intBitsToFloat(wire);
            case HEALTH -> Quantization.dequantizeFraction(wire,
                    format.quantized() ? Quantization.HEALTH_FRACTION_BITS : RAW_HEALTH_BITS);
        };
    }
}
