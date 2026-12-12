package ua.diploma.survivors;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Увесь код в одному модулі, тож компілятор не завадить, скажімо, ігровому серверу звернутися
 * до бази. Ці межі — частина архітектури (ADR-006), тому їх стереже тест.
 */
class ArchitectureTest {

    private static final Path ROOT = Path.of("src/main/java/ua/diploma/survivors");
    private static final String PROJECT = "ua.diploma.survivors.";

    @Test
    void protocolKnowsNothingAboutTheRest() throws IOException {
        assertNoImports("protocol", PROJECT + "game", PROJECT + "backend", PROJECT + "bots", "org.springframework");
    }

    @Test
    void gameServerDoesNotDependOnBackendOrSpring() throws IOException {
        assertNoImports("game", PROJECT + "backend", PROJECT + "bots", "org.springframework", "jakarta", "java.sql");
    }

    @Test
    void backendDoesNotDependOnGameServer() throws IOException {
        assertNoImports("backend", PROJECT + "game", PROJECT + "bots");
    }

    /** Симуляція — чиста гра: її можна крутити в тестах без мережі й сесій. */
    @Test
    void simulationDoesNotDependOnNetwork() throws IOException {
        assertNoImports("game/sim", PROJECT + "game.net", PROJECT + "game.match", PROJECT + "game.replication");
    }

    private static void assertNoImports(String directory, String... forbidden) throws IOException {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(ROOT.resolve(directory))) {
            files = walk.filter(f -> f.toString().endsWith(".java")).toList();
        }
        assertThat(files).isNotEmpty();
        for (Path file : files) {
            // Шукаємо не лише import: повне ім'я класу посеред коду — така сама залежність.
            String source = Files.readString(file);
            for (String name : forbidden) {
                assertThat(source.contains(name + ".")).as("%s uses %s", file, name).isFalse();
            }
        }
    }
}
