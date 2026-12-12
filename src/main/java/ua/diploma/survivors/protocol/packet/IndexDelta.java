package ua.diploma.survivors.protocol.packet;

import ua.diploma.survivors.protocol.ProtocolException;

/**
 * Компактний запис індексів сутностей (NETWORK_PROTOCOL.md §5.3).
 *
 * <p>Сутності в секції снапшота йдуть за зростанням індексу слота, тож замість повних 16 біт
 * на кожну пишемо лише «скільки слотів пропустили від попередньої»:
 *
 * <pre>
 * 0 + 4 біти   — пропуск 0..15      (5 біт; типовий випадок у щільно заповненому сховищі)
 * 10 + 8 біт   — пропуск 0..255     (10 біт)
 * 11 + 16 біт  — будь-який пропуск  (18 біт)
 * </pre>
 *
 * Перший запис секції рахується від «попереднього» індексу −1, тож слот 0 кодується як пропуск 0.
 */
public final class IndexDelta {

    /** Значення «попереднього індексу» перед першим записом секції. */
    public static final int START = -1;

    private IndexDelta() {
    }

    public static void write(BitWriter w, int previousIndex, int index) {
        int gap = index - previousIndex - 1;
        if (gap < 0 || index > 0xFFFF) {
            throw new IllegalArgumentException("indices must be increasing u16: " + previousIndex + " -> " + index);
        }
        if (gap < 16) {
            w.writeBits(0, 1);
            w.writeBits(gap, 4);
        } else if (gap < 256) {
            w.writeBits(0b01, 2); // біти йдуть молодшим першим: спершу 1, потім 0
            w.writeBits(gap, 8);
        } else {
            w.writeBits(0b11, 2);
            w.writeBits(gap, 16);
        }
    }

    public static int read(BitReader r, int previousIndex) {
        int gap;
        if (!r.readBool()) {
            gap = r.readBits(4);
        } else if (!r.readBool()) {
            gap = r.readBits(8);
        } else {
            gap = r.readBits(16);
        }
        int index = previousIndex + 1 + gap;
        if (index > 0xFFFF) {
            throw new ProtocolException("entity index out of range: " + index);
        }
        return index;
    }
}
