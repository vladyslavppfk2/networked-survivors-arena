package ua.diploma.survivors.protocol.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPair;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.diploma.survivors.protocol.Gear;
import ua.diploma.survivors.protocol.Hero;
import ua.diploma.survivors.protocol.Loadout;
import ua.diploma.survivors.protocol.message.HandshakeMessages;
import ua.diploma.survivors.protocol.packet.DisconnectReason;

class ConnectTokensTest {

    private static final long NOW = 1_800_000_000_000L;
    private final KeyPair keys = Ed25519Keys.generate();
    private final UUID me = UUID.randomUUID();
    private final UUID friend = UUID.randomUUID();

    private ConnectToken token(UUID user, long expiresAt) {
        return new ConnectToken(UUID.randomUUID(), user, "Тарас",
                new Loadout(Hero.MAGE, Gear.STORM_STAFF, Gear.WIND_AMULET, 0b11111_00011), List.of(me, friend), NOW, expiresAt, new byte[16]);
    }

    @Test
    void validTokenIsAccepted() throws TokenException {
        ConnectToken original = token(me, NOW + 30_000);
        byte[] signed = ConnectTokens.sign(original, keys.getPrivate());

        ConnectToken verified = ConnectTokens.verify(signed, keys.getPublic(), NOW);

        assertThat(verified.userId()).isEqualTo(me);
        assertThat(verified.displayName()).isEqualTo("Тарас");
        assertThat(verified.loadout())
                .isEqualTo(new Loadout(Hero.MAGE, Gear.STORM_STAFF, Gear.WIND_AMULET, 0b11111_00011));
        assertThat(verified.roster()).containsExactly(me, friend);
        assertThat(verified.rosterIndex()).isZero();
        assertThat(signed.length).isLessThanOrEqualTo(HandshakeMessages.MAX_TOKEN_SIZE);
    }

    @Test
    void tamperedTokenIsRejected() {
        byte[] signed = ConnectTokens.sign(token(me, NOW + 30_000), keys.getPrivate());
        signed[20] ^= 1; // хтось спробував підмінити userId

        assertThatThrownBy(() -> ConnectTokens.verify(signed, keys.getPublic(), NOW))
                .isInstanceOfSatisfying(TokenException.class,
                        e -> assertThat(e.reason()).isEqualTo(DisconnectReason.INVALID_TOKEN));
    }

    @Test
    void tokenSignedByAnotherKeyIsRejected() {
        byte[] signed = ConnectTokens.sign(token(me, NOW + 30_000), Ed25519Keys.generate().getPrivate());

        assertThatThrownBy(() -> ConnectTokens.verify(signed, keys.getPublic(), NOW))
                .isInstanceOf(TokenException.class);
    }

    @Test
    void expiredTokenIsRejected() {
        byte[] signed = ConnectTokens.sign(token(me, NOW + 30_000), keys.getPrivate());

        assertThatThrownBy(() -> ConnectTokens.verify(signed, keys.getPublic(), NOW + 30_000))
                .isInstanceOfSatisfying(TokenException.class,
                        e -> assertThat(e.reason()).isEqualTo(DisconnectReason.TOKEN_EXPIRED));
    }

    @Test
    void userOutsideRosterIsRejected() {
        byte[] signed = ConnectTokens.sign(token(UUID.randomUUID(), NOW + 30_000), keys.getPrivate());

        assertThatThrownBy(() -> ConnectTokens.verify(signed, keys.getPublic(), NOW))
                .isInstanceOfSatisfying(TokenException.class,
                        e -> assertThat(e.reason()).isEqualTo(DisconnectReason.NOT_IN_ROSTER));
    }

    @Test
    void keysSurviveTextEncoding() throws TokenException {
        byte[] signed = ConnectTokens.sign(token(me, NOW + 1), Ed25519Keys.decodePrivate(Ed25519Keys.encode(keys.getPrivate())));
        assertThat(ConnectTokens.verify(signed, Ed25519Keys.decodePublic(Ed25519Keys.encode(keys.getPublic())), NOW))
                .isNotNull();
    }
}
