package ua.diploma.survivors.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigLoaderTest {

    @TempDir
    Path tmp;

    @Test
    void defaultsAreLoadedFromClasspath() {
        ServerConfig config = ConfigLoader.load(null, Map.of());

        assertThat(config.network().port()).isEqualTo(7777);
        assertThat(config.simulation().tickRate()).isEqualTo(30);
        assertThat(config.simulation().snapshotRateHz()).isEqualTo(15.0);
        assertThat(config.replication().mode()).isEqualTo(ServerConfig.ReplicationMode.FULL);
        assertThat(config.replication().interest()).isEqualTo(ServerConfig.InterestMode.OFF);
        assertThat(config.replication().quantization()).isFalse();
    }

    @Test
    void fileOverridesDefaultsAndEnvOverridesFile() throws IOException {
        Path file = write("""
                simulation:
                  tickRate: 60
                replication:
                  mode: delta
                  interest: grid
                  quantization: on
                """);

        ServerConfig config = ConfigLoader.load(file, Map.of(
                "SURVIVORS_SIMULATION_TICK_RATE", "20",
                "SURVIVORS_REPLICATION_BUDGET_BYTES", "2360"));

        assertThat(config.simulation().tickRate()).isEqualTo(20);
        assertThat(config.replication().mode()).isEqualTo(ServerConfig.ReplicationMode.DELTA);
        assertThat(config.replication().interest()).isEqualTo(ServerConfig.InterestMode.GRID);
        assertThat(config.replication().quantization()).isTrue();
        assertThat(config.replication().budgetBytes()).isEqualTo(2360);
    }

    @Test
    void unquotedOffIsAcceptedForEnumSwitches() throws IOException {
        Path file = write("""
                replication:
                  interest: off
                  priority: off
                """);

        ServerConfig config = ConfigLoader.load(file, Map.of());

        assertThat(config.replication().interest()).isEqualTo(ServerConfig.InterestMode.OFF);
        assertThat(config.replication().priority()).isEqualTo(ServerConfig.PriorityMode.OFF);
    }

    @Test
    void unknownKeyIsRejected() throws IOException {
        Path file = write("""
                simulation:
                  tickRat: 60
                """);

        assertThatThrownBy(() -> ConfigLoader.load(file, Map.of()))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("simulation.tickRat");
    }

    @Test
    void outOfRangeValueIsRejected() {
        assertThatThrownBy(() -> ConfigLoader.load(null, Map.of("SURVIVORS_SIMULATION_TICK_RATE", "0")))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("simulation.tickRate");
    }

    @Test
    void unknownEnumValueIsRejected() {
        assertThatThrownBy(() -> ConfigLoader.load(null, Map.of("SURVIVORS_REPLICATION_MODE", "magic")))
                .isInstanceOf(ConfigException.class)
                .hasMessageContaining("replication.mode");
    }

    @Test
    void envNamesAreUpperSnakeCase() {
        assertThat(ConfigLoader.envName("network.port")).isEqualTo("SURVIVORS_NETWORK_PORT");
        assertThat(ConfigLoader.envName("replication.lagCompensation")).isEqualTo("SURVIVORS_REPLICATION_LAG_COMPENSATION");
    }

    @Test
    void repositoryDevConfigIsValid() {
        Path devConfig = Path.of(System.getProperty("survivors.repoRoot"), "game-server", "config", "server.yaml");
        assertThat(ConfigLoader.load(devConfig, Map.of())).isNotNull();
    }

    private Path write(String yaml) throws IOException {
        Path file = tmp.resolve("server.yaml");
        Files.writeString(file, yaml);
        return file;
    }
}
