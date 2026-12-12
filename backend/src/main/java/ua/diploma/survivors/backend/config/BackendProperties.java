package ua.diploma.survivors.backend.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Налаштування backend-а (секція {@code survivors} в application.yml).
 *
 * <p>Секрети не мають значень за замовчуванням: без них застосунок не стартує. Краще впасти
 * одразу, ніж тихо працювати з ключем, який лежить у відкритому репозиторії.
 */
@Validated
@ConfigurationProperties("survivors")
public record BackendProperties(
        @NotNull @Valid Auth auth,
        @NotNull @Valid GameServer gameServer,
        @NotNull @Valid Lobby lobby,
        @NotNull @Valid Match match) {

    /**
     * @param jwtSecret            ключ HS256, щонайменше 32 символи (256 біт)
     * @param rateLimitPerMinute   скільки запитів до {@code /auth/**} дозволено з однієї адреси за хвилину
     */
    public record Auth(
            @NotBlank @Size(min = 32) String jwtSecret,
            @NotNull Duration accessTokenTtl,
            @NotNull Duration refreshTokenTtl,
            @Min(1) int rateLimitPerMinute) {
    }

    /**
     * @param publicHost                адреса, за якою game server доступний гравцям
     * @param secret                    спільний секрет для {@code /internal/**}
     * @param connectTokenPrivateKeyFile приватний ключ Ed25519; публічна половина — у game server
     */
    public record GameServer(
            @NotBlank String publicHost,
            @Min(1) @Max(65_535) int publicPort,
            @NotBlank String version,
            @NotBlank @Size(min = 16) String secret,
            @NotBlank String connectTokenPrivateKeyFile,
            @NotNull Duration connectTokenTtl) {
    }

    /** @param memberTimeout скільки учасник може не опитувати лобі, перш ніж його з нього приберуть */
    public record Lobby(@NotNull Duration memberTimeout) {
    }

    /**
     * @param staleTimeout       матч без звіту довше за цей час вважаємо перерваним
     * @param maxDamagePerSecond стеля правдоподібної шкоди одного гравця за секунду
     */
    public record Match(@NotNull Duration staleTimeout, @Min(1) int maxDamagePerSecond) {
    }
}
