package ua.diploma.survivors.backend.hero;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ua.diploma.survivors.backend.common.CurrentUser;
import ua.diploma.survivors.backend.hero.HeroService.HeroesView;
import ua.diploma.survivors.protocol.Hero;

/** Рівні героїв і їхні дерева прокачки. Кожна дія повертає всіх героїв одразу. */
@RestController
@RequestMapping("/api/v1/heroes")
class HeroController {

    private final HeroService heroes;

    HeroController(HeroService heroes) {
        this.heroes = heroes;
    }

    /** @param talents бітова маска відкритих вузлів; 0 — скинути дерево */
    record TalentsRequest(int talents) {
    }

    @GetMapping
    HeroesView view(@AuthenticationPrincipal Jwt jwt) {
        return heroes.view(CurrentUser.id(jwt));
    }

    @PostMapping("/{hero}/talents")
    HeroesView setTalents(@PathVariable Hero hero, @RequestBody TalentsRequest request, @AuthenticationPrincipal Jwt jwt) {
        return heroes.setTalents(CurrentUser.id(jwt), hero, request.talents());
    }
}
