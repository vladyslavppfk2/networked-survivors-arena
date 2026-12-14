package ua.diploma.survivors.backend.match;

import ua.diploma.survivors.backend.match.MatchReport.FinalStatus;
import ua.diploma.survivors.backend.match.MatchReport.Outcome;
import ua.diploma.survivors.backend.match.MatchReport.ParticipantReport;

/**
 * Скільки золота дає матч. Сума однакова для всієї команди: інакше гравці змагалися б між собою
 * за вбивства, а гра кооперативна.
 */
final class GoldReward {

    /** Коротші матчі не оплачуються, інакше вигідно було б одразу програвати й починати знову. */
    static final long MIN_DURATION_MS = 60_000;

    private static final int PER_WAVE = 10;
    private static final int KILLS_PER_COIN = 10;
    private static final int VICTORY = 100;

    private GoldReward() {
    }

    static int of(MatchReport report, ParticipantReport player) {
        if (report.outcome() == Outcome.ABORTED || report.durationMs() < MIN_DURATION_MS) {
            return 0;
        }
        long gold = (long) PER_WAVE * report.wavesReached()
                + report.totalEnemiesKilled() / KILLS_PER_COIN
                + (report.outcome() == Outcome.VICTORY ? VICTORY : 0)
                + report.chestGold();
        // Хто вийшов і не повернувся, отримує частку за свій час у матчі.
        if (player.finalStatus() == FinalStatus.DISCONNECTED) {
            gold = gold * player.survivalTimeMs() / report.durationMs();
        }
        return Math.toIntExact(gold);
    }
}
