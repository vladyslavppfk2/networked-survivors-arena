package ua.diploma.survivors.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.Gear;

class ShopApiTest extends BackendTestBase {

    private static final String SHOP = "/api/v1/shop";
    private static final String KNIGHT = SHOP + "/loadouts/KNIGHT";

    @Test
    void newPlayerSeesWholeCatalogueAndOwnsNothing() throws Exception {
        get(SHOP, newPlayer())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gold").value(0))
                .andExpect(jsonPath("$.items.length()").value(Gear.values().length))
                .andExpect(jsonPath("$.items[?(@.owned == true)]").isEmpty())
                .andExpect(jsonPath("$.items[?(@.code == 'SPEAR')].hero").value("KNIGHT"))
                .andExpect(jsonPath("$.loadouts.length()").value(4));
        get(SHOP, null).andExpect(status().isUnauthorized());
    }

    @Test
    void boughtItemCanBeEquippedAndTakenOff() throws Exception {
        Player player = newPlayer();
        giveGold(player, 1500);
        buy(player, Gear.SPEAR).andExpect(status().isOk()).andExpect(jsonPath("$.gold").value(700));
        buy(player, Gear.WIND_AMULET).andExpect(status().isOk()).andExpect(jsonPath("$.gold").value(100));

        post(KNIGHT, player, "{\"weapon\":\"SPEAR\",\"amulet\":\"WIND_AMULET\"}")
                .andExpect(jsonPath("$.loadouts[0].hero").value("KNIGHT"))
                .andExpect(jsonPath("$.loadouts[0].weapon").value("SPEAR"))
                .andExpect(jsonPath("$.loadouts[0].amulet").value("WIND_AMULET"));
        post(KNIGHT, player, "{\"weapon\":\"\",\"amulet\":\"WIND_AMULET\"}")
                .andExpect(jsonPath("$.loadouts[0].weapon").isEmpty())
                .andExpect(jsonPath("$.loadouts[0].amulet").value("WIND_AMULET"));
        assertJournalMatchesBalance(player);
    }

    @Test
    void purchaseWithoutEnoughGoldChangesNothing() throws Exception {
        Player player = newPlayer();
        giveGold(player, Gear.SPEAR.price - 1);
        buy(player, Gear.SPEAR).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_ENOUGH_GOLD"));
        get(SHOP, player)
                .andExpect(jsonPath("$.gold").value(Gear.SPEAR.price - 1))
                .andExpect(jsonPath("$.items[?(@.owned == true)]").isEmpty());
    }

    /** Десять одночасних кліків: один куплений предмет, одне списання, баланс не піде в мінус. */
    @Test
    void simultaneousClicksChargeOnce() throws Exception {
        Player player = newPlayer();
        giveGold(player, 5000);
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(10)) {
            List<Future<Integer>> clicks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                clicks.add(pool.submit(() -> buy(player, Gear.HAMMER).andReturn().getResponse().getStatus()));
            }
            for (Future<Integer> click : clicks) {
                statuses.add(click.get());
            }
        }
        assertThat(statuses).containsOnlyOnce(200).containsOnly(200, 409);
        get(SHOP, player).andExpect(jsonPath("$.gold").value(5000 - Gear.HAMMER.price));
        assertJournalMatchesBalance(player);
    }

    /** Грошей на один предмет, а купують одразу кілька різних. */
    @Test
    void differentItemsCannotSpendTheSameGold() throws Exception {
        Player player = newPlayer();
        giveGold(player, 800);
        long bought = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            List<Future<Integer>> clicks = new ArrayList<>();
            for (Gear gear : List.of(Gear.SPEAR, Gear.HAMMER, Gear.LONGBOW, Gear.GIANT_AXE)) {
                clicks.add(pool.submit(() -> buy(player, gear).andReturn().getResponse().getStatus()));
            }
            for (Future<Integer> click : clicks) {
                bought += click.get() == 200 ? 1 : 0;
            }
        }
        assertThat(bought).isEqualTo(1);
        get(SHOP, player).andExpect(jsonPath("$.gold").value(0));
    }

    @Test
    void cannotEquipWhatIsNotOwnedOrDoesNotFit() throws Exception {
        Player player = newPlayer();
        giveGold(player, 2000);
        buy(player, Gear.LONGBOW);
        buy(player, Gear.WIND_AMULET);
        post(KNIGHT, player, "{\"weapon\":\"SPEAR\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_OWNED"));
        post(KNIGHT, player, "{\"weapon\":\"LONGBOW\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("WRONG_SLOT"));
        post(KNIGHT, player, "{\"weapon\":\"WIND_AMULET\"}").andExpect(status().isBadRequest());
        post(KNIGHT, player, "{\"amulet\":\"LONGBOW\"}").andExpect(status().isBadRequest());
        post(KNIGHT, player, "{\"amulet\":\"NO_SUCH\"}").andExpect(status().isNotFound());
        post(SHOP + "/loadouts/DRAGON", player, "{}").andExpect(status().isBadRequest());
        post(SHOP + "/items/NO_SUCH/buy", player, null).andExpect(status().isNotFound());
    }

    private org.springframework.test.web.servlet.ResultActions buy(Player player, Gear item) throws Exception {
        return post(SHOP + "/items/" + item + "/buy", player, null);
    }

    private void assertJournalMatchesBalance(Player player) {
        assertThat(jdbc.queryForObject("select sum(amount) from gold_transactions where user_id = ?", Long.class, player.id()))
                .isEqualTo(jdbc.queryForObject("select gold from player_profiles where user_id = ?", Long.class, player.id()));
    }
}
