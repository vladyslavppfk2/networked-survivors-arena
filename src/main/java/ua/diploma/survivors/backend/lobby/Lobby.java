package ua.diploma.survivors.backend.lobby;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Loadout;

/**
 * Стан одного лобі. Сам по собі не потокобезпечний — усі звернення йдуть під замком
 * {@link LobbyService}.
 */
final class Lobby {

    static final class Member {
        final UUID userId;
        final String displayName;
        Hero hero = Hero.DEFAULT;
        /** Герой і спорядження на момент старту: посеред матчу квиток має лишатися тим самим. */
        Loadout matchLoadout;
        boolean ready;
        Instant lastSeen;

        Member(UUID userId, String displayName, Instant now) {
            this.userId = userId;
            this.displayName = displayName;
            this.lastSeen = now;
        }
    }

    final String code;
    /** Порядок приєднання; перший у списку — господар лобі. */
    final List<Member> members = new ArrayList<>();
    /** Поточний матч або {@code null}, якщо лобі ще збирається. */
    UUID matchId;
    /** Склад матчу на момент старту: саме він підписаний у квитках, навіть якщо хтось потім вийде з лобі. */
    List<UUID> matchRoster = List.of();

    Lobby(String code) {
        this.code = code;
    }

    Member find(UUID userId) {
        for (Member member : members) {
            if (member.userId.equals(userId)) {
                return member;
            }
        }
        return null;
    }

    UUID hostId() {
        return members.getFirst().userId;
    }

    boolean inMatch() {
        return matchId != null;
    }

    void matchClosed() {
        matchId = null;
        matchRoster = List.of();
        members.forEach(m -> m.ready = false);
    }
}
