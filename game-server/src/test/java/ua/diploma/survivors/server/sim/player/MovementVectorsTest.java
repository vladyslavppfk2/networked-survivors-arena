package ua.diploma.survivors.server.sim.player;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.server.tools.MovementVectors;

/**
 * Еталонні траєкторії в shared-protocol мають збігатися з тим, як рухає гравця сервер зараз.
 *
 * <p>Якщо тест упав після зміни {@link PlayerMovement} — це не обов'язково помилка, але це
 * сигнал: зміна рухової моделі ламає prediction на клієнті, доки C#-версію не оновлено так само.
 * Якщо зміна навмисна — перегенеруйте файл ({@code gradlew :game-server:generateMovementVectors})
 * і оновіть C#-код.
 */
class MovementVectorsTest {

    @Test
    void committedVectorsMatchCurrentServerMovement() throws IOException {
        Path file = Path.of(System.getProperty("survivors.repoRoot", "..")).resolve(MovementVectors.FILE);
        assertThat(file).as("run gradlew :game-server:generateMovementVectors").exists();

        String committed = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertThat(committed).isEqualTo(MovementVectors.generate());
    }
}
