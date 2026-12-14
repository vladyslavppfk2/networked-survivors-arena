package ua.diploma.survivors.backend.shop;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ua.diploma.survivors.backend.common.CurrentUser;
import ua.diploma.survivors.backend.shop.ShopService.ShopView;
import ua.diploma.survivors.protocol.Hero;

/** Кожна дія повертає весь магазин: клієнтові не треба самому вгадувати новий баланс. */
@RestController
@RequestMapping("/api/v1/shop")
class ShopController {

    private final ShopService shop;

    ShopController(ShopService shop) {
        this.shop = shop;
    }

    /** Порожнє або відсутнє поле — нічого не вдягнено. */
    record LoadoutRequest(String weapon, String amulet) {
    }

    @GetMapping
    ShopView view(@AuthenticationPrincipal Jwt jwt) {
        return shop.view(CurrentUser.id(jwt));
    }

    /** Ціну клієнт не надсилає: її знає лише сервер. */
    @PostMapping("/items/{code}/buy")
    ShopView buy(@PathVariable String code, @AuthenticationPrincipal Jwt jwt) {
        return shop.buy(CurrentUser.id(jwt), code);
    }

    @PostMapping("/loadouts/{hero}")
    ShopView equip(@PathVariable Hero hero, @RequestBody LoadoutRequest request, @AuthenticationPrincipal Jwt jwt) {
        return shop.equip(CurrentUser.id(jwt), hero, request.weapon(), request.amulet());
    }
}
