package ua.diploma.survivors.backend.auth;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.diploma.survivors.backend.auth.AuthController.RegisterRequest;
import ua.diploma.survivors.backend.auth.AuthController.TokenPair;
import ua.diploma.survivors.backend.common.ApiException;
import ua.diploma.survivors.backend.common.UuidV7;
import ua.diploma.survivors.backend.config.BackendProperties;
import ua.diploma.survivors.backend.profile.ProfileService;

@Service
class AuthService {

    /** BCrypt враховує лише перші 72 байти пароля; довші чесніше відхилити, ніж мовчки обрізати. */
    private static final int MAX_PASSWORD_BYTES = 72;

    private final UserRepository users;
    private final ProfileService profiles;
    private final RefreshTokenService refreshTokens;
    private final PasswordEncoder passwords;
    private final JwtEncoder jwt;
    private final BackendProperties properties;
    private final Clock clock;
    private final String dummyHash;

    AuthService(UserRepository users, ProfileService profiles, RefreshTokenService refreshTokens,
                PasswordEncoder passwords, JwtEncoder jwt, BackendProperties properties, Clock clock) {
        this.users = users;
        this.profiles = profiles;
        this.refreshTokens = refreshTokens;
        this.passwords = passwords;
        this.jwt = jwt;
        this.properties = properties;
        this.clock = clock;
        this.dummyHash = passwords.encode("no such user");
    }

    @Transactional
    UUID register(RegisterRequest request) {
        requireHashable(request.password());
        if (users.usernameTaken(request.username())) {
            throw usernameTaken();
        }
        if (users.emailTaken(request.email())) {
            throw ApiException.conflict("EMAIL_TAKEN", "Email is already registered");
        }
        User user = new User(UuidV7.next(clock), request.username(), request.email(),
                passwords.encode(request.password()), clock.instant());
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException race) {
            // Хтось зайняв те саме ім'я між перевіркою і вставкою — останнє слово за індексом у БД.
            throw usernameTaken();
        }
        profiles.create(user.getId(), request.displayName());
        return user.getId();
    }

    @Transactional
    TokenPair login(String login, String password) {
        User user = users.findByLogin(login).orElse(null);
        // Хеш рахуємо навіть для неіснуючого користувача: інакше за швидкою відповіддю
        // можна було б дізнатися, які імена зареєстровані.
        boolean matches = password.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_BYTES
                && passwords.matches(password, user == null ? dummyHash : user.getPasswordHash());
        if (user == null || !matches) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Wrong login or password");
        }
        user.loggedIn(clock.instant());
        return issuePair(user.getId());
    }

    @Transactional(noRollbackFor = ApiException.class)
    TokenPair refresh(String refreshToken) {
        return issuePair(refreshTokens.consume(refreshToken));
    }

    void logout(String refreshToken) {
        refreshTokens.revoke(refreshToken);
    }

    private TokenPair issuePair(UUID userId) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(now.plus(properties.auth().accessTokenTtl()))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String access = jwt.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new TokenPair(access, refreshTokens.issue(userId), properties.auth().accessTokenTtl().toSeconds());
    }

    private static void requireHashable(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw ApiException.badRequest("PASSWORD_TOO_LONG", "Password must not exceed 72 bytes in UTF-8");
        }
    }

    private static ApiException usernameTaken() {
        return ApiException.conflict("USERNAME_TAKEN", "Username is already taken");
    }
}
