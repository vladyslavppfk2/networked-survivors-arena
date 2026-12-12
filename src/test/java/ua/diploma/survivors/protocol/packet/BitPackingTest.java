package ua.diploma.survivors.protocol.packet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Random;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.ProtocolException;

class BitPackingTest {

    @Test
    void valuesOfDifferentWidthsSurviveRoundTrip() {
        byte[] buf = new byte[64];
        BitWriter w = new BitWriter(buf, 0, buf.length);
        w.writeUnsigned(5, 3);
        w.writeSigned(-100, 8);
        w.writeBool(true);
        w.writeUnsigned(4095, 12);
        w.writeBits(0xDEADBEEF, 32);
        w.writeFloat(-3.25f);
        w.writeSigned(-1, 2);
        int bytes = w.flush();

        // 3 + 8 + 1 + 12 + 32 + 32 + 2 = 90 біт → 12 байт
        assertThat(bytes).isEqualTo(12);

        BitReader r = new BitReader(buf, 0, bytes);
        assertThat(r.readBits(3)).isEqualTo(5);
        assertThat(r.readSigned(8)).isEqualTo(-100);
        assertThat(r.readBool()).isTrue();
        assertThat(r.readBits(12)).isEqualTo(4095);
        assertThat(r.readBits(32)).isEqualTo(0xDEADBEEF);
        assertThat(r.readFloat()).isEqualTo(-3.25f);
        assertThat(r.readSigned(2)).isEqualTo(-1);
    }

    @Test
    void bitOrderIsLeastSignificantFirst() {
        // Фіксуємо порядок біт на рівні байтів — від нього залежить сумісність із C#.
        byte[] buf = new byte[2];
        BitWriter w = new BitWriter(buf, 0, 2);
        w.writeBits(0b1, 1);
        w.writeBits(0b10, 2);
        w.writeBits(0b11111, 5);
        w.writeBits(0xA, 4);
        w.flush();

        assertThat(buf[0] & 0xFF).isEqualTo(0b11111_10_1);
        assertThat(buf[1] & 0xFF).isEqualTo(0x0A);
    }

    @Test
    void randomRoundTrip() {
        Random random = new Random(42);
        byte[] buf = new byte[4096];
        int[] widths = new int[500];
        int[] values = new int[500];
        BitWriter w = new BitWriter(buf, 0, buf.length);
        for (int i = 0; i < widths.length; i++) {
            widths[i] = 1 + random.nextInt(32);
            values[i] = random.nextInt() >>> (32 - widths[i]); // випадкове число рівно на widths[i] біт
            w.writeBits(values[i], widths[i]);
        }
        int bytes = w.flush();
        BitReader r = new BitReader(buf, 0, bytes);
        for (int i = 0; i < widths.length; i++) {
            assertThat(r.readBits(widths[i])).as("value #%d", i).isEqualTo(values[i]);
        }
    }

    @Test
    void writingPastCapacityIsProtocolError() {
        BitWriter w = new BitWriter(new byte[2], 0, 2);
        w.writeBits(0xFFFF, 16);
        assertThatThrownBy(() -> w.writeBits(1, 8)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void readingPastEndIsProtocolError() {
        BitReader r = new BitReader(new byte[]{1, 2}, 0, 2);
        r.readBits(16);
        assertThatThrownBy(() -> r.readBits(1)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void outOfRangeValuesAreRejectedInsteadOfSilentlyTruncated() {
        BitWriter w = new BitWriter(new byte[8], 0, 8);
        assertThatThrownBy(() -> w.writeUnsigned(8, 3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> w.writeSigned(128, 8)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> w.writeSigned(-129, 8)).isInstanceOf(IllegalArgumentException.class);
    }
}
