package ua.diploma.survivors.game.sim;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Еталонні траєкторії в shared-protocol мають збігатися з тим, як рухає гравця сервер зараз.
 *
 * <p>Якщо тест упав після зміни {@link PlayerMovement} — це не обов'язково помилка, але це
 * сигнал: зміна рухової моделі ламає prediction на клієнті, доки C#-версію не оновлено так само.
 * Якщо зміна навмисна — перегенеруйте файл ({@code gradlew generateMovementVectors})
 * і оновіть C#-код.
 */
class MovementVectorsTest {

    @Test
    void committedVectorsMatchCurrentServerMovement() throws IOException {
        assertUpToDate(MovementVectors.FILE, MovementVectors.generate());
        assertUpToDate(MovementVectors.WALLS_FILE, MovementVectors.generateWalls());
    }

    private static void assertUpToDate(Path file, String expected) throws IOException {
        assertThat(file).as("run gradlew generateMovementVectors").exists();

        String committed = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertThat(committed).isEqualTo(expected);
    }
}
