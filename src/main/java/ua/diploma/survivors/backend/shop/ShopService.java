package ua.diploma.survivors.backend.shop;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.diploma.survivors.backend.common.ApiException;
import ua.diploma.survivors.protocol.Gear;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Loadout;

/**
 * Золото, покупки і спорядження.
 *
 * <p>Тут прямий SQL, а не JPA: правила тримаються на умовах самих запитів («списати, якщо вистачає»,
 * «додати, якщо ще немає»), тому два одночасні запити не можуть ні піти в мінус, ні купити двічі.
 */
@Service
public class ShopService {

    private final JdbcClient db;

    ShopService(JdbcClient db) {
        this.db = db;
    }

    /** @param hero чия це зброя; {@code null} — амулет, він підходить усім */
    record ItemView(Gear code, Hero hero, int price, boolean owned) {
    }

    record LoadoutView(Hero hero, Gear weapon, Gear amulet) {
    }

    record ShopView(long gold, List<ItemView> items, List<LoadoutView> loadouts) {
    }

    @Transactional(readOnly = true)
    ShopView view(UUID userId) {
        long gold = db.sql("select gold from player_profiles where user_id = ?").param(userId)
                .query(Long.class).optional()
                .orElseThrow(() -> ApiException.notFound("PLAYER_NOT_FOUND", "No such player"));
        Set<String> owned = new HashSet<>(db.sql("select item from player_items where user_id = ?").param(userId)
                .query(String.class).list());
        List<ItemView> items = Arrays.stream(Gear.values())
                .map(g -> new ItemView(g, g.hero, g.price, owned.contains(g.name())))
                .toList();
        List<LoadoutView> loadouts = Arrays.stream(Hero.values())
                .map(hero -> loadout(userId, hero))
                .map(l -> new LoadoutView(l.hero(), l.weapon(), l.amulet()))
                .toList();
        return new ShopView(gold, items, loadouts);
    }

    /** Подвійний клік не спише гроші двічі: другий запит упреться в уже куплений предмет. */
    @Transactional
    public ShopView buy(UUID userId, String code) {
        Gear item = parse(code);
        if (db.sql("insert into player_items (user_id, item) values (?, ?) on conflict do nothing")
                .params(userId, item.name()).update() == 0) {
            throw ApiException.conflict("ALREADY_OWNED", "The item is already bought");
        }
        if (db.sql("update player_profiles set gold = gold - :price where user_id = :user and gold >= :price")
                .param("price", item.price).param("user", userId).update() == 0) {
            throw ApiException.conflict("NOT_ENOUGH_GOLD", "The item costs " + item.price); // відкочує й предмет
        }
        db.sql("insert into gold_transactions (user_id, amount, item) values (?, ?, ?)")
                .params(userId, -item.price, item.name()).update();
        return view(userId);
    }

    /** Порожній код — зняти предмет. Діє з наступного матчу: у поточному спорядження вже у квитку. */
    @Transactional
    public ShopView equip(UUID userId, Hero hero, String weaponCode, String amuletCode) {
        Loadout loadout;
        try {
            loadout = new Loadout(hero, parse(weaponCode), parse(amuletCode));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("WRONG_SLOT", e.getMessage());
        }
        requireOwned(userId, loadout.weapon());
        requireOwned(userId, loadout.amulet());
        db.sql("""
                insert into player_loadouts (user_id, hero, weapon, amulet) values (?, ?, ?, ?)
                on conflict (user_id, hero) do update set weapon = excluded.weapon, amulet = excluded.amulet""")
                .params(Arrays.asList(userId, hero.name(), name(loadout.weapon()), name(loadout.amulet()))).update();
        return view(userId);
    }

    @Transactional(readOnly = true)
    public Loadout loadout(UUID userId, Hero hero) {
        return db.sql("select weapon, amulet from player_loadouts where user_id = ? and hero = ?")
                .params(userId, hero.name())
                .query((row, n) -> new Loadout(hero, parse(row.getString("weapon")), parse(row.getString("amulet"))))
                .optional()
                .orElseGet(() -> Loadout.basic(hero));
    }

    /** Нагорода за матч. Викликається в транзакції, яка приймає звіт: або все, або нічого. */
    @Transactional
    public void reward(UUID userId, UUID matchId, int gold) {
        if (gold == 0) {
            return;
        }
        db.sql("insert into gold_transactions (user_id, amount, match_id) values (?, ?, ?)")
                .params(userId, gold, matchId).update();
        db.sql("update player_profiles set gold = gold + ? where user_id = ?").params(gold, userId).update();
    }

    private void requireOwned(UUID userId, Gear item) {
        if (item != null && db.sql("select count(*) from player_items where user_id = ? and item = ?")
                .params(userId, item.name()).query(Integer.class).single() == 0) {
            throw ApiException.conflict("NOT_OWNED", "Buy " + item + " first");
        }
    }

    private static String name(Gear item) {
        return item == null ? null : item.name();
    }

    private static Gear parse(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return Arrays.stream(Gear.values()).filter(g -> g.name().equals(code)).findFirst()
                .orElseThrow(() -> ApiException.notFound("ITEM_NOT_FOUND", "No such item"));
    }
}
