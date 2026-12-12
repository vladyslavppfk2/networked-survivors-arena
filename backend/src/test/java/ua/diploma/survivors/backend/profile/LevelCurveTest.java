package ua.diploma.survivors.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LevelCurveTest {

    @Test
    void levelChangesExactlyAtTheThreshold() {
        assertThat(LevelCurve.levelFor(0)).isEqualTo(1);
        assertThat(LevelCurve.levelFor(99)).isEqualTo(1);
        assertThat(LevelCurve.levelFor(100)).isEqualTo(2);
        assertThat(LevelCurve.levelFor(299)).isEqualTo(2);
        assertThat(LevelCurve.levelFor(300)).isEqualTo(3);
    }
}
