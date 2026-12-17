package ua.diploma.survivors.backend.match;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import ua.diploma.survivors.backend.match.MatchService.HistoryEntry;

interface MatchRepository extends JpaRepository<MatchEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from MatchEntity m where m.id = :id")
    Optional<MatchEntity> findForUpdate(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from MatchEntity m where m.status in :statuses and m.createdAt < :before")
    List<MatchEntity> findCreatedBefore(List<MatchStatus> statuses, Instant before);

    /** Лише матчі з прийнятим результатом: незавершені та відхилені в історії нічого не скажуть. */
    @Query(value = """
            select new ua.diploma.survivors.backend.match.MatchService$HistoryEntry(
                m.id, r.outcome, m.finishedAt, r.totalDurationMs, r.wavesReached,
                p.hero, p.kills, p.damageDealt, p.experienceGained, p.survivalTimeMs, p.goldGained, p.finalStatus)
            from ParticipantEntity p
                join MatchEntity m on m.id = p.matchId
                join ResultEntity r on r.matchId = p.matchId
            where p.userId = :userId
            order by m.finishedAt desc""",
            countQuery = """
            select count(r) from ParticipantEntity p join ResultEntity r on r.matchId = p.matchId
            where p.userId = :userId""")
    Page<HistoryEntry> history(UUID userId, Pageable page);
}
