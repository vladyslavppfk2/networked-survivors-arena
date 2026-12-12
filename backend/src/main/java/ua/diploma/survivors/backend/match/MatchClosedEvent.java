package ua.diploma.survivors.backend.match;

import java.util.UUID;

/** Матч завершився — байдуже, чим саме. За цією подією лобі знову відкривається для наступної гри. */
public record MatchClosedEvent(UUID matchId) {
}
