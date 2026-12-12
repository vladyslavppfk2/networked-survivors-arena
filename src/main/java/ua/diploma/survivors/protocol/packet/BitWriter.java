package ua.diploma.survivors.protocol.packet;

import ua.diploma.survivors.protocol.ProtocolException;

/**
 * Пише значення довільної бітової ширини в масив байтів.
 *
 * <p>Біти йдуть від молодшого до старшого (LSB-first), байти — по порядку. Тобто потік
 * виглядає як одне довге little-endian число. Це те саме, що «32-бітні слова в little-endian»
 * зі специфікації, тільки без вимоги дописувати слово до кінця — останній байт може бути
 * неповним, і ми не витрачаємо на нього зайвих 3 байти.
 *
 * <p>Навіщо взагалі біти: координата ворога після квантизації займає 16 біт, напрямок — 6,
 * здоров'я — 5. Якби кожне поле займало цілий байт або int, снапшот на 500 ворогів був би
 * в рази більшим (див. PERFORMANCE.md §2).
 *
 * <p>Об'єкт одноразовий і не потокобезпечний: створили, записали пакет, викликали {@link #flush()}.
 */
public final class BitWriter {

    private final byte[] buffer;
    private final int start;
    private final int limit;

    // Накопичувач: сюди складаємо біти, а повні байти одразу скидаємо в buffer.
    // Більше ніж 7 + 32 біти тут ніколи не буває, тож long вистачає з запасом.
    private long scratch;
    private int scratchBits;
    private int position;
    private boolean flushed;

    public BitWriter(byte[] buffer, int offset, int maxLength) {
        this.buffer = buffer;
        this.start = offset;
        this.limit = offset + maxLength;
        this.position = offset;
    }

    /** Записує молодші {@code bits} біт значення (1..32). Старші біти просто відкидаються. */
    public void writeBits(int value, int bits) {
        if (bits < 1 || bits > 32) {
            throw new IllegalArgumentException("bits must be in [1, 32], got " + bits);
        }
        if (flushed) {
            throw new IllegalStateException("BitWriter already flushed");
        }
        long masked = value & ((1L << bits) - 1);
        scratch |= masked << scratchBits;
        scratchBits += bits;
        while (scratchBits >= 8) {
            putByte((byte) scratch);
            scratch >>>= 8;
            scratchBits -= 8;
        }
    }

    /**
     * Беззнакове значення, яке ще й перевіряємо на діапазон. Тихо обрізати старші біти тут
     * небезпечно: помилка в коді перетворилась би на «дивні» дані на іншому боці.
     */
    public void writeUnsigned(int value, int bits) {
        if (bits < 32 && (value < 0 || value >= (1 << bits))) {
            throw new IllegalArgumentException(value + " does not fit into " + bits + " unsigned bits");
        }
        writeBits(value, bits);
    }

    /** Знакове значення у доповнювальному коді (як звичайний int, тільки коротший). */
    public void writeSigned(int value, int bits) {
        int min = -(1 << (bits - 1));
        int max = (1 << (bits - 1)) - 1;
        if (value < min || value > max) {
            throw new IllegalArgumentException(value + " does not fit into " + bits + " signed bits");
        }
        writeBits(value, bits);
    }

    public void writeBool(boolean value) {
        writeBits(value ? 1 : 0, 1);
    }

    /** float без втрати точності — 32 «сирі» біти IEEE 754. */
    public void writeFloat(float value) {
        writeBits(Float.floatToRawIntBits(value), 32);
    }

    /** Скільки біт уже записано. Потрібно, щоб рахувати, скільки ще влізе в бюджет снапшота. */
    public int bitsWritten() {
        return (position - start) * 8 + scratchBits;
    }

    /**
     * Дописує останній неповний байт. Повертає, скільки байтів зайняв увесь записаний потік.
     */
    public int flush() {
        if (!flushed) {
            if (scratchBits > 0) {
                putByte((byte) scratch);
                scratch = 0;
                scratchBits = 0;
            }
            flushed = true;
        }
        return position - start;
    }

    private void putByte(byte b) {
        if (position >= limit) {
            throw new ProtocolException("BitWriter overflow: payload does not fit into the packet");
        }
        buffer[position++] = b;
    }
}
