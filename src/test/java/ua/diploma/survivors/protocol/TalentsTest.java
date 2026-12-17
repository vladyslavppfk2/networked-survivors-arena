package ua.diploma.survivors.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TalentsTest {

    @Test
    void levelGrowsWithExperienceAndStopsAtMax() {
        assertThat(Talents.level(0)).isEqualTo(1);
        assertThat(Talents.level(Talents.experienceFor(2) - 1)).isEqualTo(1);
        assertThat(Talents.level(Talents.experienceFor(2))).isEqualTo(2);
        assertThat(Talents.experienceFor(3)).isEqualTo(3L * Talents.EXPERIENCE_STEP);
        assertThat(Talents.level(Long.MAX_VALUE / 2)).isEqualTo(Talents.MAX_LEVEL);
    }

    @Test
    void maxLevelBuysExactlyTwoBranches() {
        int branch = (1 << Talents.PER_BRANCH) - 1;
        assertThat(Talents.spent(branch)).isEqualTo(6);
        assertThat(Talents.problem(branch | branch << 5, Talents.MAX_LEVEL)).isNull();
        assertThat(Talents.problem(branch | branch << 5 | 1 << 10, Talents.MAX_LEVEL)).contains("not enough points");
    }

    @Test
    void nodeNeedsThePreviousOneInItsBranch() {
        assertThat(Talents.connected(0b1)).isTrue();
        assertThat(Talents.connected(0b10)).isFalse();
        assertThat(Talents.connected(1 << 5)).isTrue(); // перший вузол другої гілки
        assertThat(Talents.connected(1 << 15)).isFalse(); // такого вузла немає
        assertThatThrownBy(() -> new Loadout(Hero.KNIGHT, null, null, 0b100)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyHeroHasFullTreeEndingWithSpecialNodes() {
        for (Hero hero : Hero.values()) {
            assertThat(Talents.node(hero, 4).effect()).isEqualTo(Talents.Effect.HEAVY_BLOW);
            assertThat(Talents.node(hero, 9).effect()).isEqualTo(Talents.Effect.SECOND_WIND);
            assertThat(Talents.node(hero, 14).effect()).isEqualTo(Talents.Effect.RALLY);
        }
    }
}
