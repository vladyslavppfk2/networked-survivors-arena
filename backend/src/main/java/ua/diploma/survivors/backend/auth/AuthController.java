package ua.diploma.survivors.backend.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ua.diploma.survivors.backend.profile.DisplayName;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final AuthService auth;

    AuthController(AuthService auth) {
        this.auth = auth;
    }

    record RegisterRequest(
            @NotNull @Pattern(regexp = "[A-Za-z0-9_]{3,32}", message = "3-32 latin letters, digits or _")
            String username,
            @NotBlank @Email @Size(max = 254) String email,
            @NotNull @Size(min = 8, message = "at least 8 characters") String password,
            @NotNull @DisplayName String displayName) {
    }

    record RegisterResponse(UUID userId) {
    }

    /** @param login ім'я користувача або email */
    record LoginRequest(@NotBlank String login, @NotBlank String password) {
    }

    record RefreshRequest(@NotBlank String refreshToken) {
    }

    /** @param expiresIn скільки секунд діє accessToken */
    record TokenPair(String accessToken, String refreshToken, long expiresIn) {
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    RegisterResponse register(@Valid @RequestBody RegisterRequest request) {
        return new RegisterResponse(auth.register(request));
    }

    @PostMapping("/login")
    TokenPair login(@Valid @RequestBody LoginRequest request) {
        return auth.login(request.login(), request.password());
    }

    @PostMapping("/refresh")
    TokenPair refresh(@Valid @RequestBody RefreshRequest request) {
        return auth.refresh(request.refreshToken());
    }

    /** Access token не потрібен: він міг уже протермінуватись, а сам refresh token і є доказом. */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@Valid @RequestBody RefreshRequest request) {
        auth.logout(request.refreshToken());
    }
}
