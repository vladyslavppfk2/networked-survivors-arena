package ua.diploma.survivors.backend.match;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ua.diploma.survivors.backend.common.CurrentUser;
import ua.diploma.survivors.backend.common.PageResponse;
import ua.diploma.survivors.backend.match.MatchService.HistoryEntry;
import ua.diploma.survivors.backend.match.MatchService.MatchDetails;

@RestController
@RequestMapping("/api/v1")
class MatchController {

    private final MatchService matches;

    MatchController(MatchService matches) {
        this.matches = matches;
    }

    @GetMapping("/players/{userId}/matches")
    PageResponse<HistoryEntry> history(@PathVariable UUID userId,
                                       @RequestParam(defaultValue = "0") @Min(0) @Max(100_000) int page,
                                       @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return matches.history(userId, page, size);
    }

    @GetMapping("/matches/{matchId}")
    MatchDetails details(@PathVariable UUID matchId, @AuthenticationPrincipal Jwt jwt) {
        return matches.details(matchId, CurrentUser.id(jwt));
    }
}
