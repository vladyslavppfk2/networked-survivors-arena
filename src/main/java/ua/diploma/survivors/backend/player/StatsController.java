package ua.diploma.survivors.backend.player;

import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import ua.diploma.survivors.backend.player.StatsService.StatsView;

@RestController
class StatsController {

    private final StatsService stats;

    StatsController(StatsService stats) {
        this.stats = stats;
    }

    @GetMapping("/api/v1/players/{userId}/stats")
    StatsView stats(@PathVariable UUID userId) {
        return stats.view(userId);
    }
}
