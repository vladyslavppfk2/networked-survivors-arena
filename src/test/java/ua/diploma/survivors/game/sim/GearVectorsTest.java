package ua.diploma.survivors.game.sim;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.jupiter.api.Test;

/** Магазин показує числа з цього файла — він мусить відповідати справжньому балансу. */
class GearVectorsTest {

    @Test
    void committedFileMatchesCurrentBalance() throws IOException {
        assertThat(GearVectors.FILE).as("run gradlew generateGearVectors").exists();
        String committed = Files.readString(GearVectors.FILE, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertThat(committed).isEqualTo(GearVectors.generate());
    }
}
