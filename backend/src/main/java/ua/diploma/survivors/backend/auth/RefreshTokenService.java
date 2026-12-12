package ua.diploma.survivors.backend.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.diploma.survivors.backend.common.ApiException;
import ua.diploma.survivors.backend.common.UuidV7;
import ua.diploma.survivors.backend.config.BackendProperties;

/**
 * Refresh-токени з ротацією: кожен дійсний рівно один раз.
 *
 * <p>Якщо вже використаний токен з'являється вдруге, хтось має його копію — і невідомо,
 * справжній гравець зараз перед нами чи зловмисник. Тому відкликаємо всі токени користувача:
 * обом доведеться увійти з паролем.
 */
@Service
class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);
    private static final int TOKEN_BYTES = 32;

    private final RefreshTokenRepository tokens;
    private final BackendProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    RefreshTokenService(RefreshTokenRepository tokens, BackendProperties properties, Clock clock) {
        this.tokens = tokens;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    String issue(UUID userId) {
        byte[] raw = new byte[TOKEN_BYTES];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant now = clock.instant();
        tokens.save(new RefreshToken(UuidV7.next(clock), userId, hash(token), now,
                now.plus(properties.auth().refreshTokenTtl())));
        return token;
    }

    /**
     * «Гасить» токен і повертає його власника. Виняток не відкочує транзакцію: відкликання
     * всіх токенів після повторного використання має зберегтися.
     */
    @Transactional(noRollbackFor = ApiException.class)
    UUID consume(String token) {
        Instant now = clock.instant();
        RefreshToken stored = tokens.findForUpdate(hash(token)).orElseThrow(RefreshTokenService::invalid);
        if (stored.isRevoked()) {
            int revoked = tokens.revokeAll(stored.getUserId(), now);
            log.warn("Refresh token reuse for user {}: {} active tokens revoked", stored.getUserId(), revoked);
            throw invalid();
        }
        if (stored.isExpired(now)) {
            throw invalid();
        }
        stored.revoke(now);
        return stored.getUserId();
    }

    /** Вихід. Невідомий або вже відкликаний токен — не помилка: мета й так досягнута. */
    @Transactional
    void revoke(String token) {
        tokens.findForUpdate(hash(token))
                .filter(t -> !t.isRevoked())
                .ifPresent(t -> t.revoke(clock.instant()));
    }

    @Scheduled(fixedDelayString = "PT1H")
    @Transactional
    void deleteExpired() {
        tokens.deleteExpired(clock.instant());
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "Refresh token is not valid");
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
