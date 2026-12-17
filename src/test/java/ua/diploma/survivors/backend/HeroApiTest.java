package ua.diploma.survivors.backend;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.Talents;

class HeroApiTest extends BackendTestBase {

    private static final String HEROES = "/api/v1/heroes";
    private static final String KNIGHT = HEROES + "/KNIGHT/talents";

    @Test
    void newPlayerHasFourHeroesOnFirstLevel() throws Exception {
        get(HEROES, newPlayer())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxLevel").value(Talents.MAX_LEVEL))
                .andExpect(jsonPath("$.heroes.length()").value(4))
                .andExpect(jsonPath("$.heroes[0].level").value(1))
                .andExpect(jsonPath("$.heroes[0].points").value(0))
                .andExpect(jsonPath("$.heroes[0].nextLevelExperience").value(Talents.experienceFor(2)));
        get(HEROES, null).andExpect(status().isUnauthorized());
    }

    @Test
    void talentsNeedPointsAndThePreviousNode() throws Exception {
        Player player = newPlayer();
        post(KNIGHT, player, "{\"talents\":1}").andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("INVALID_TALENTS"));

        heroExperience(player, "KNIGHT", Talents.experienceFor(4)); // рівень 4 — три очки
        post(KNIGHT, player, "{\"talents\":2}").andExpect(status().is(422)); // без першого вузла
        post(KNIGHT, player, "{\"talents\":7}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.heroes[0].talents").value(7))
                .andExpect(jsonPath("$.heroes[0].spent").value(3));
        post(KNIGHT, player, "{\"talents\":15}").andExpect(status().is(422)); // четверте очко

        post(KNIGHT, player, "{\"talents\":0}").andExpect(jsonPath("$.heroes[0].talents").value(0)); // скидання безкоштовне
    }

    @Test
    void maxLevelIsEnoughForTwoBranchesButNotThree() throws Exception {
        Player player = newPlayer();
        heroExperience(player, "MAGE", Talents.experienceFor(Talents.MAX_LEVEL) * 10);
        String mage = HEROES + "/MAGE/talents";
        int twoBranches = (1 << 10) - 1;
        post(mage, player, "{\"talents\":" + twoBranches + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.heroes[2].level").value(Talents.MAX_LEVEL));
        post(mage, player, "{\"talents\":" + (twoBranches | 1 << 10) + "}").andExpect(status().is(422));
    }

    private void heroExperience(Player player, String hero, long experience) {
        jdbc.update("insert into hero_progress (user_id, hero, experience) values (?, ?, ?)", player.id(), hero, experience);
    }
}
