package ua.diploma.survivors.protocol.replication;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

/**
 * Якщо тест упав — змінився формат снапшота, і C#-клієнт його вже не прочитає. Якщо зміна навмисна:
 * {@code gradlew generateSnapshotVectors}, скопіювати файл у клієнт і поправити там кодек.
 */
class SnapshotVectorsTest {

    @Test
    void committedVectorsMatchTheCode() throws IOException {
        assertThat(Files.readString(SnapshotVectors.FILE)).isEqualTo(SnapshotVectors.generate());
    }
}
