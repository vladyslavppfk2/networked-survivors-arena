package ua.diploma.survivors.backend.internal;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ua.diploma.survivors.backend.match.MatchReport;
import ua.diploma.survivors.backend.match.MatchService;

/** Ендпоінти для game server-а. Доступ — лише зі спільним секретом, див. SecurityConfig. */
@RestController
@RequestMapping("/internal/matches/{matchId}")
class InternalMatchController {

    private final MatchService matches;

    InternalMatchController(MatchService matches) {
        this.matches = matches;
    }

    @PostMapping("/started")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void started(@PathVariable UUID matchId) {
        matches.started(matchId);
    }

    @PostMapping("/result")
    void result(@PathVariable UUID matchId, @Valid @RequestBody MatchReport report) {
        matches.finish(matchId, report);
    }
}
