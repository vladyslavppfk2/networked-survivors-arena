package ua.diploma.survivors.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.DatagramChannel;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.ProtocolConstants;
import ua.diploma.survivors.protocol.token.Ed25519Keys;
import ua.diploma.survivors.server.config.ConfigLoader;

class GameServerTest {

    private GameServer server;

    @BeforeEach
    void start() throws Exception {
        // Порт 0 — ОС обирає вільний, тести не конфліктують із запущеним сервером.
        server = new GameServer(ConfigLoader.load(null, Map.of(
                "SURVIVORS_NETWORK_BIND_ADDRESS", "127.0.0.1",
                "SURVIVORS_NETWORK_PORT", "0",
                "SURVIVORS_NETWORK_ADMIN_PORT", "0",
                "SURVIVORS_METRICS_ENABLED", "false")),
                Ed25519Keys.generate().getPublic());
        server.start();
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
    }

    @Test
    void healthEndpointReportsUp() throws Exception {
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> response = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.adminAddress().getPort() + "/health"))
                            .timeout(Duration.ofSeconds(5)).build(),
                    HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("\"status\":\"UP\"").contains("\"protocolVersion\":1");
        }
    }

    @Test
    void udpPacketsAreReceivedAndInvalidOnesRejected() throws Exception {
        try (DatagramChannel client = DatagramChannel.open()) {
            ByteBuffer valid = ByteBuffer.allocate(ProtocolConstants.HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            valid.putShort((short) ProtocolConstants.PROTOCOL_ID).put((byte) ProtocolConstants.PROTOCOL_VERSION).rewind();
            ByteBuffer wrongMagic = ByteBuffer.allocate(ProtocolConstants.HEADER_SIZE);
            ByteBuffer tooShort = ByteBuffer.allocate(3);

            client.send(valid, server.udpAddress());
            client.send(wrongMagic, server.udpAddress());
            client.send(tooShort, server.udpAddress());

            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while ((server.transport().packetsReceived() < 3 || server.transport().packetsRejected() < 2)
                    && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
        }

        assertThat(server.transport().packetsReceived()).isEqualTo(3);
        assertThat(server.transport().packetsRejected()).isEqualTo(2);
    }
}
