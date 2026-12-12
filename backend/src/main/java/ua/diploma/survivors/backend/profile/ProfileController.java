package ua.diploma.survivors.backend.profile;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ua.diploma.survivors.backend.common.CurrentUser;
import ua.diploma.survivors.backend.profile.ProfileService.ProfileView;

@RestController
@RequestMapping("/api/v1/profiles/me")
class ProfileController {

    private final ProfileService profiles;

    ProfileController(ProfileService profiles) {
        this.profiles = profiles;
    }

    record UpdateRequest(@NotNull @DisplayName String displayName) {
    }

    @GetMapping
    ProfileView me(@AuthenticationPrincipal Jwt jwt) {
        return profiles.view(CurrentUser.id(jwt));
    }

    @PatchMapping
    ProfileView update(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody UpdateRequest request) {
        return profiles.rename(CurrentUser.id(jwt), request.displayName());
    }
}
