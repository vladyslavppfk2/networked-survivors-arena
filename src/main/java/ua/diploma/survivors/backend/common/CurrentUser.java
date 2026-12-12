package ua.diploma.survivors.backend.common;

import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/** Хто робить запит: {@code sub} у нашому JWT — це завжди id користувача. */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static UUID id(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
