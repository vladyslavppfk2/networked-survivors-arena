package ua.diploma.survivors.server.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.security.SecureRandom;
import org.junit.jupiter.api.Test;

class HandshakeCookiesTest {

    private final HandshakeCookies cookies = new HandshakeCookies(new SecureRandom());
    private final InetSocketAddress client = new InetSocketAddress("10.0.0.5", 50123);

    @Test
    void cookieIsValidForTheSameAddressWithinTimeLimit() {
        byte[] cookie = cookies.issue(client, 1_000_000);
        assertThat(cookies.verify(cookie, client, 1_000_000 + HandshakeCookies.VALIDITY_MILLIS)).isTrue();
    }

    @Test
    void cookieFromAnotherAddressOrPortIsRejected() {
        byte[] cookie = cookies.issue(client, 1_000_000);
        assertThat(cookies.verify(cookie, new InetSocketAddress("10.0.0.6", 50123), 1_000_000)).isFalse();
        assertThat(cookies.verify(cookie, new InetSocketAddress("10.0.0.5", 50124), 1_000_000)).isFalse();
    }

    @Test
    void expiredOrForgedCookieIsRejected() {
        byte[] cookie = cookies.issue(client, 1_000_000);
        assertThat(cookies.verify(cookie, client, 1_000_000 + HandshakeCookies.VALIDITY_MILLIS + 1)).isFalse();

        byte[] forged = cookie.clone();
        forged[0] ^= 1;
        assertThat(cookies.verify(forged, client, 1_000_000)).isFalse();

        // Cookie іншого сервера (інший секрет) теж не підходить.
        byte[] foreign = new HandshakeCookies(new SecureRandom()).issue(client, 1_000_000);
        assertThat(cookies.verify(foreign, client, 1_000_000)).isFalse();
    }
}
