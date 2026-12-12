package ua.diploma.survivors.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AuthRateLimitFilterTest {

    private long now = 1_000_000;
    private final Clock clock = new Clock() {
        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(now);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    };

    @Test
    void bucketEmptiesPerAddressAndRefillsWithTime() {
        AuthRateLimitFilter filter = new AuthRateLimitFilter(6, clock);
        for (int i = 0; i < 6; i++) {
            assertThat(filter.tryAcquire("10.0.0.1")).isTrue();
        }
        assertThat(filter.tryAcquire("10.0.0.1")).isFalse();
        assertThat(filter.tryAcquire("10.0.0.2")).as("other addresses are not affected").isTrue();

        now += 10_000; // 6 на хвилину = один запит на 10 с
        assertThat(filter.tryAcquire("10.0.0.1")).isTrue();
        assertThat(filter.tryAcquire("10.0.0.1")).isFalse();
    }

    @Test
    void clockGoingBackDoesNotLockAddressOut() {
        AuthRateLimitFilter filter = new AuthRateLimitFilter(6, clock);
        assertThat(filter.tryAcquire("10.0.0.1")).isTrue();
        now -= 900_000;
        assertThat(filter.tryAcquire("10.0.0.1")).isTrue();
    }

    @Test
    void excessRequestGets429AndDoesNotReachTheApplication() throws Exception {
        AuthRateLimitFilter filter = new AuthRateLimitFilter(1, clock);
        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), new MockFilterChain());

        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(new MockHttpServletRequest(), response, chain);

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(chain.getRequest()).isNull();
    }
}
