package ua.diploma.survivors.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ProtocolConstantsTest {

    @Test
    void versionMatchesSharedSpecification() throws IOException {
        Path versionFile = Path.of(System.getProperty("survivors.repoRoot"), "shared-protocol", "PROTOCOL_VERSION");
        int sharedVersion = Integer.parseInt(Files.readString(versionFile).trim());
        assertThat(ProtocolConstants.PROTOCOL_VERSION).isEqualTo(sharedVersion);
    }

    @Test
    void payloadFitsIntoPacket() {
        assertThat(ProtocolConstants.MAX_PAYLOAD_SIZE)
                .isEqualTo(ProtocolConstants.MAX_PACKET_SIZE - ProtocolConstants.HEADER_SIZE)
                .isPositive();
        assertThat(ProtocolConstants.CONNECT_REQUEST_PADDED_SIZE).isLessThanOrEqualTo(ProtocolConstants.MAX_PACKET_SIZE);
    }
}
