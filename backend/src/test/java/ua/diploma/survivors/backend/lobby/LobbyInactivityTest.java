package ua.diploma.survivors.backend.lobby;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ua.diploma.survivors.backend.BackendTestBase;
import ua.diploma.survivors.backend.lobby.LobbyService.LobbyState;
import ua.diploma.survivors.backend.lobby.LobbyService.LobbyView;

class LobbyInactivityTest extends BackendTestBase {

    @Autowired
    LobbyService lobbies;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    @Test
    void silentMemberIsRemovedAndHostRolePassesOn() throws Exception {
        Player host = newPlayer();
        Player guest = newPlayer();
        String code = lobbies.create(host.id()).lobbyCode();
        lobbies.join(code, guest.id());

        // Господар закрив гру, а гість і далі опитує лобі.
        clock.advance(Duration.ofSeconds(20));
        lobbies.get(code, guest.id());
        clock.advance(Duration.ofSeconds(20));
        lobbies.removeInactive();

        LobbyView view = lobbies.get(code, guest.id());
        assertThat(view.members()).singleElement().satisfies(member -> {
            assertThat(member.userId()).isEqualTo(guest.id());
            assertThat(member.host()).isTrue();
        });
    }

    @Test
    void nobodyIsRemovedWhileTheMatchIsRunning() throws Exception {
        Player player = newPlayer();
        String code = lobbies.create(player.id()).lobbyCode();
        lobbies.setReady(code, player.id(), true);
        lobbies.start(code, player.id());

        clock.advance(Duration.ofMinutes(10));
        lobbies.removeInactive();

        assertThat(lobbies.get(code, player.id()).state()).isEqualTo(LobbyState.IN_MATCH);
    }
}
