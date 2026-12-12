package ua.diploma.survivors.protocol.packet;

import ua.diploma.survivors.protocol.ProtocolException;

/**
 * Дзеркальна пара до {@link BitWriter}: читає біти в тому самому порядку (LSB-first).
 *
 * <p>Найважливіше тут — ніколи не читати за межами пакета. Дані приходять з мережі,
 * тобто від будь-кого, тому спроба прочитати більше, ніж є, — це звичайна ситуація
 * «прийшло сміття», а не баг. Кидаємо {@link ProtocolException}, і пакет відкидається.
 */
public final class BitReader {

    private final byte[] buffer;
    private final int limit;

    private long scratch;
    private int scratchBits;
    private int position;

    public BitReader(byte[] buffer, int offset, int length) {
        this.buffer = buffer;
        this.position = offset;
        this.limit = offset + length;
    }

    public int readBits(int bits) {
        if (bits < 1 || bits > 32) {
            throw new IllegalArgumentException("bits must be in [1, 32], got " + bits);
        }
        while (scratchBits < bits) {
            if (position >= limit) {
                throw new ProtocolException("BitReader: read past the end of the packet");
            }
            scratch |= (buffer[position++] & 0xFFL) << scratchBits;
            scratchBits += 8;
        }
        int value = (int) (scratch & ((1L << bits) - 1));
        scratch >>>= bits;
        scratchBits -= bits;
        return value;
    }

    /** Читає знакове значення і розширює знак до повного int. */
    public int readSigned(int bits) {
        int raw = readBits(bits);
        int shift = 32 - bits;
        return (raw << shift) >> shift;
    }

    public boolean readBool() {
        return readBits(1) != 0;
    }

    public float readFloat() {
        return Float.intBitsToFloat(readBits(32));
    }
}
