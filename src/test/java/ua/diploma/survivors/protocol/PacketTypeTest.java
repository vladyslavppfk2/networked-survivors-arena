package ua.diploma.survivors.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PacketTypeTest {

    @Test
    void everyTypeRoundTripsThroughItsCode() {
        for (PacketType type : PacketType.values()) {
            assertThat(PacketType.fromCode(type.code())).isSameAs(type);
        }
    }

    @Test
    void unknownCodesAreRejected() {
        assertThat(PacketType.fromCode(0x00)).isNull();
        assertThat(PacketType.fromCode(0xFF)).isNull();
        assertThat(PacketType.fromCode(-1)).isNull();
        assertThat(PacketType.fromCode(256)).isNull();
    }
}
