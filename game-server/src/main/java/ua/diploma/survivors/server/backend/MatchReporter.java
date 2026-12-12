package ua.diploma.survivors.server.backend;

import java.util.List;
import java.util.UUID;
import ua.diploma.survivors.protocol.message.GameplayMessages.MatchEnd;

/**
 * Куди матч повідомляє про свій початок і підсумок. Методи викликаються з потоку матчу,
 * тому не мають права блокуватись: ані мережі, ані диска в них чекати не можна.
 */
public interface MatchReporter extends AutoCloseable {

    /** Сервер без backend-а: локальні експерименти й тести з dev-токенами. */
    MatchReporter NONE = new MatchReporter() {
        @Override
        public void matchStarted(UUID matchId) {
        }

        @Override
        public void matchEnded(UUID matchId, List<UUID> roster, MatchEnd result) {
        }
    };

    /** Зайшов перший гравець. */
    void matchStarted(UUID matchId);

    /** @param roster склад матчу; {@code clientIndex} у результаті — це позиція в цьому списку */
    void matchEnded(UUID matchId, List<UUID> roster, MatchEnd result);

    @Override
    default void close() {
    }
}
