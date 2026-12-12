package ua.diploma.survivors.backend.lobby;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ua.diploma.survivors.backend.common.CurrentUser;
import ua.diploma.survivors.backend.lobby.LobbyService.LobbyView;

@RestController
@RequestMapping("/api/v1/lobbies")
class LobbyController {

    private final LobbyService lobbies;

    LobbyController(LobbyService lobbies) {
        this.lobbies = lobbies;
    }

    record ReadyRequest(@NotNull Boolean ready) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    LobbyView create(@AuthenticationPrincipal Jwt jwt) {
        return lobbies.create(CurrentUser.id(jwt));
    }

    @GetMapping("/{code}")
    LobbyView get(@PathVariable String code, @AuthenticationPrincipal Jwt jwt) {
        return lobbies.get(code, CurrentUser.id(jwt));
    }

    @PostMapping("/{code}/join")
    LobbyView join(@PathVariable String code, @AuthenticationPrincipal Jwt jwt) {
        return lobbies.join(code, CurrentUser.id(jwt));
    }

    @PostMapping("/{code}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void leave(@PathVariable String code, @AuthenticationPrincipal Jwt jwt) {
        lobbies.leave(code, CurrentUser.id(jwt));
    }

    @PostMapping("/{code}/ready")
    LobbyView ready(@PathVariable String code, @Valid @RequestBody ReadyRequest request,
                    @AuthenticationPrincipal Jwt jwt) {
        return lobbies.setReady(code, CurrentUser.id(jwt), request.ready());
    }

    /** 202: матч створено, а свій квиток кожен учасник забирає з {@code GET /lobbies/{code}}. */
    @PostMapping("/{code}/start")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void start(@PathVariable String code, @AuthenticationPrincipal Jwt jwt) {
        lobbies.start(code, CurrentUser.id(jwt));
    }
}
