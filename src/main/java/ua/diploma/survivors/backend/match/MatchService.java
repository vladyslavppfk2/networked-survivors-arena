package ua.diploma.survivors.backend.match;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.diploma.survivors.backend.common.ApiException;
import ua.diploma.survivors.backend.common.BackendProperties;
import ua.diploma.survivors.backend.common.PageResponse;
import ua.diploma.survivors.backend.common.UuidV7;
import ua.diploma.survivors.backend.hero.HeroService;
import ua.diploma.survivors.backend.match.MatchReport.FinalStatus;
import ua.diploma.survivors.backend.match.MatchReport.Outcome;
import ua.diploma.survivors.backend.match.MatchReport.ParticipantReport;
import ua.diploma.survivors.backend.player.ProfileService;
import ua.diploma.survivors.backend.player.StatsService;
import ua.diploma.survivors.backend.shop.ShopService;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.ProtocolConstants;

/** Життєвий цикл матчу в базі: створення з лобі → старт → прийом результату. */
@Service
public class MatchService {

    private static final Logger log = LoggerFactory.getLogger(MatchService.class);

    private final MatchRepository matches;
    private final ParticipantRepository participants;
    private final ResultRepository results;
    private final ProfileService profiles;
    private final StatsService stats;
    private final ShopService shop;
    private final HeroService heroes;
    private final ApplicationEventPublisher events;
    private final BackendProperties properties;
    private final MatchReportValidator validator;
    private final Clock clock;

    MatchService(MatchRepository matches, ParticipantRepository participants, ResultRepository results,
                 ProfileService profiles, StatsService stats, ShopService shop, HeroService heroes,
                 ApplicationEventPublisher events, BackendProperties properties, Clock clock) {
        this.matches = matches;
        this.participants = participants;
        this.results = results;
        this.profiles = profiles;
        this.stats = stats;
        this.shop = shop;
        this.heroes = heroes;
        this.events = events;
        this.properties = properties;
        this.validator = new MatchReportValidator(properties.match().maxDamagePerSecond());
        this.clock = clock;
    }

    /** Хто і за кого грає. */
    public record Entrant(UUID userId, Hero hero) {
    }

    /** Рядок історії: підсумок матчу і власні показники гравця в ньому. */
    public record HistoryEntry(UUID matchId, Outcome outcome, Instant finishedAt, long durationMs, int wavesReached,
                               Hero hero, int kills, long damageDealt, int experienceGained, long survivalTimeMs,
                               int goldGained, FinalStatus finalStatus) {
    }

    /** {@code result} порожній, доки матч триває або якщо звіт відхилено. */
    public record MatchDetails(UUID matchId, MatchStatus status, String difficulty, Instant createdAt,
                               Instant startedAt, Instant finishedAt, ResultView result,
                               List<ParticipantView> participants) {
    }

    public record ResultView(Outcome outcome, int wavesReached, int totalEnemiesKilled, int totalEnemiesSpawned,
                             long durationMs) {
    }

    public record ParticipantView(UUID userId, String displayName, int slotIndex, Hero hero, int kills, long damageDealt,
                                  long damageReceived, int experienceGained, long survivalTimeMs,
                                  int goldGained, FinalStatus finalStatus) {
    }

    /** @param entrants учасники в порядку слотів: позиція в списку стане {@code clientIndex} у грі */
    @Transactional
    public UUID create(List<Entrant> entrants) {
        UUID id = UuidV7.next(clock);
        matches.saveAndFlush(new MatchEntity(id, properties.gameServer().version(),
                ProtocolConstants.PROTOCOL_VERSION, clock.instant()));
        for (int slot = 0; slot < entrants.size(); slot++) {
            Entrant entrant = entrants.get(slot);
            participants.save(new ParticipantEntity(id, entrant.userId(), slot, entrant.hero()));
        }
        log.info("Match {} allocated for {} players", id, entrants.size());
        return id;
    }

    /** Повторне або запізніле (після результату) повідомлення просто ігноруємо. */
    @Transactional
    public void started(UUID matchId) {
        MatchEntity match = findForUpdate(matchId);
        if (match.getStatus() == MatchStatus.ALLOCATED) {
            match.started(clock.instant());
        }
    }

    /**
     * Приймає звіт: усе або нічого, в одній транзакції. Рядок матчу заблокований, тому два
     * однакові звіти (game server повторює їх при збоях мережі) не нарахують досвід і золото двічі.
     *
     * <p>{@code noRollbackFor}: відхилений звіт має лишити по собі статус REJECTED.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public void finish(UUID matchId, MatchReport report) {
        MatchEntity match = findForUpdate(matchId);
        List<ParticipantEntity> roster = participants.findByMatchIdOrderBySlotIndex(matchId);
        if (!match.isOpen()) {
            if (isRepeated(matchId, roster, report)) {
                return;
            }
            throw ApiException.conflict("MATCH_ALREADY_CLOSED", "Match is " + match.getStatus());
        }

        Map<UUID, ParticipantEntity> byUser = roster.stream()
                .collect(Collectors.toMap(ParticipantEntity::getUserId, Function.identity()));
        Instant now = clock.instant();
        events.publishEvent(new MatchClosedEvent(matchId));

        Optional<String> problem = validator.findProblem(report, byUser.keySet(), match.getCreatedAt(), now);
        if (problem.isPresent()) {
            match.closed(MatchStatus.REJECTED, now, null);
            log.warn("Match {}: report rejected, {}: {}", matchId, problem.get(), report);
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "REPORT_REJECTED", problem.get());
        }

        boolean aborted = report.outcome() == Outcome.ABORTED;
        match.closed(aborted ? MatchStatus.ABORTED : MatchStatus.FINISHED, now, report.durationMs());
        results.save(new ResultEntity(matchId, report));
        report.participants().forEach(p -> byUser.get(p.userId()).apply(p));
        // Перервані матчі лишаються в історії, але ні досвіду, ні золота не дають: інакше вигідно було б
        // набрати трохи вбивств і одразу вийти.
        if (!aborted) {
            reward(matchId, report, byUser);
        }
        log.info("Match {} closed: {} after {} ms", matchId, report.outcome(), report.durationMs());
    }

    private void reward(UUID matchId, MatchReport report, Map<UUID, ParticipantEntity> byUser) {
        // Профілі блокуються в сталому порядку, щоб два матчі зі спільними гравцями
        // не могли заблокувати один одного навхрест.
        report.participants().stream()
                .sorted(Comparator.comparing(ParticipantReport::userId))
                .forEach(p -> {
                    profiles.addExperience(p.userId(), p.experienceGained());
                    heroes.addExperience(p.userId(), byUser.get(p.userId()).getHero(), p.experienceGained());
                    stats.addMatch(p.userId(), report.outcome() == Outcome.VICTORY, p.kills(), p.damageDealt(),
                            p.survivalTimeMs());
                    int gold = GoldReward.of(report, p);
                    byUser.get(p.userId()).rewarded(gold);
                    shop.reward(p.userId(), matchId, gold);
                });
    }

    private boolean isRepeated(UUID matchId, List<ParticipantEntity> roster, MatchReport report) {
        Map<UUID, ParticipantReport> stored = roster.stream()
                .filter(p -> p.getFinalStatus() != FinalStatus.UNKNOWN)
                .collect(Collectors.toMap(ParticipantEntity::getUserId, ParticipantEntity::toReport));
        return results.findById(matchId).filter(r -> r.sameAs(report)).isPresent()
                && stored.size() == report.participants().size()
                && report.participants().stream().allMatch(p -> p.equals(stored.get(p.userId())));
    }

    /** Звіт міг не дійти ніколи (сервер упав). Не лишаємо такі матчі «вічно триваючими». */
    @Scheduled(fixedDelayString = "PT1M")
    @Transactional
    public void abortStale() {
        Instant now = clock.instant();
        List<MatchStatus> open = List.of(MatchStatus.ALLOCATED, MatchStatus.RUNNING);
        for (MatchEntity match : matches.findCreatedBefore(open, now.minus(properties.match().staleTimeout()))) {
            match.closed(MatchStatus.ABORTED, now, null);
            events.publishEvent(new MatchClosedEvent(match.getId()));
            log.warn("Match {} aborted: no report within {}", match.getId(), properties.match().staleTimeout());
        }
    }

    @Transactional(readOnly = true)
    public PageResponse<HistoryEntry> history(UUID userId, int page, int size) {
        return PageResponse.of(matches.history(userId, PageRequest.of(page, size)));
    }

    /** Деталі бачать лише учасники. Чужому відповідаємо 404, щоб не підтверджувати, що такий матч є. */
    @Transactional(readOnly = true)
    public MatchDetails details(UUID matchId, UUID viewer) {
        MatchEntity match = matches.findById(matchId).orElseThrow(MatchService::unknown);
        List<ParticipantEntity> roster = participants.findByMatchIdOrderBySlotIndex(matchId);
        if (roster.stream().noneMatch(p -> p.getUserId().equals(viewer))) {
            throw unknown();
        }
        ResultView result = results.findById(matchId)
                .map(r -> new ResultView(r.getOutcome(), r.getWavesReached(), r.getTotalEnemiesKilled(),
                        r.getTotalEnemiesSpawned(), r.getTotalDurationMs()))
                .orElse(null);
        return new MatchDetails(match.getId(), match.getStatus(), match.getDifficulty(), match.getCreatedAt(),
                match.getStartedAt(), match.getFinishedAt(), result, roster.stream().map(this::toView).toList());
    }

    private ParticipantView toView(ParticipantEntity p) {
        ParticipantReport r = p.toReport();
        return new ParticipantView(p.getUserId(), profiles.displayName(p.getUserId()), p.getSlotIndex(), p.getHero(),
                r.kills(),
                r.damageDealt(), r.damageReceived(), r.experienceGained(), r.survivalTimeMs(), p.getGoldGained(),
                r.finalStatus());
    }

    private MatchEntity findForUpdate(UUID matchId) {
        return matches.findForUpdate(matchId).orElseThrow(MatchService::unknown);
    }

    private static ApiException unknown() {
        return ApiException.notFound("MATCH_NOT_FOUND", "No such match");
    }
}
