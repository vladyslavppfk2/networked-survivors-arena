package ua.diploma.survivors.protocol.packet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.PacketType;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.ProtocolException;

class PacketFramingTest {

    private static byte[] buildPing() {
        PacketBuilder builder = new PacketBuilder();
        builder.begin(new PacketHeader(PacketType.PING, 0x12345678, 65535, 40000, 0xF0F0F0F0))
                .putShort((short) 7)
                .putLong(123L);
        int length = builder.seal();
        return Arrays.copyOf(builder.array(), length);
    }

    @Test
    void headerSurvivesRoundTrip() {
        byte[] packet = buildPing();

        assertThat(packet).hasSize(ProtocolConstants.HEADER_SIZE + 10);
        PacketHeader header = PacketReader.readHeader(packet, packet.length);
        assertThat(header).isEqualTo(new PacketHeader(PacketType.PING, 0x12345678, 65535, 40000, 0xF0F0F0F0));
        assertThat(PacketReader.payload(packet, packet.length).getShort()).isEqualTo((short) 7);
    }

    @Test
    void anyFlippedBitIsDetectedByCrc() {
        byte[] original = buildPing();
        // Пропускаємо байти 0..3: там magic/версія/тип, вони ловляться окремими перевірками.
        for (int i = 4; i < original.length; i++) {
            byte[] corrupted = original.clone();
            corrupted[i] ^= 0x01;
            int index = i;
            assertThatThrownBy(() -> PacketReader.readHeader(corrupted, corrupted.length))
                    .as("corruption at byte %d", index)
                    .isInstanceOf(ProtocolException.class);
        }
    }

    @Test
    void wrongVersionIsRejected() {
        byte[] packet = buildPing();
        packet[2] = 2;
        assertThatThrownBy(() -> PacketReader.readHeader(packet, packet.length))
                .isInstanceOf(ProtocolException.class)
                .hasMessageContaining("version");
    }

    @Test
    void tooShortPacketIsRejected() {
        assertThatThrownBy(() -> PacketReader.readHeader(new byte[10], 10)).isInstanceOf(ProtocolException.class);
    }

    @Test
    void sequenceComparisonHandlesWrapAround() {
        assertThat(SequenceNumbers.isNewer(1, 0)).isTrue();
        assertThat(SequenceNumbers.isNewer(0, 65535)).isTrue();   // після переповнення 0 новіше за 65535
        assertThat(SequenceNumbers.isNewer(65535, 0)).isFalse();
        assertThat(SequenceNumbers.isNewer(5, 5)).isFalse();
        assertThat(SequenceNumbers.distance(2, 65534)).isEqualTo(4);
        assertThat(SequenceNumbers.next(65535)).isZero();
    }
}
