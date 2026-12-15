package com.mudassirshahzad.eka.api.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * v0.6.1, ADR EX05: fixed-window counter behavior, verified with a controllable {@link Clock}
 * rather than real sleeps.
 */
class LoginRateLimiterTest {

    private static final int MAX_ATTEMPTS = 3;

    @Test
    void checkAllowed_underLimit_neverThrows() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        LoginRateLimiter limiter = new LoginRateLimiter(clock, MAX_ATTEMPTS);

        assertThatCode(() -> {
            limiter.checkAllowed("1.2.3.4");
            limiter.checkAllowed("1.2.3.4");
            limiter.checkAllowed("1.2.3.4");
        }).doesNotThrowAnyException();
    }

    @Test
    void checkAllowed_exceedsLimitWithinWindow_throws() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        LoginRateLimiter limiter = new LoginRateLimiter(clock, MAX_ATTEMPTS);

        limiter.checkAllowed("1.2.3.4");
        limiter.checkAllowed("1.2.3.4");
        limiter.checkAllowed("1.2.3.4");

        assertThatThrownBy(() -> limiter.checkAllowed("1.2.3.4"))
                .isInstanceOf(TooManyLoginAttemptsException.class);
    }

    @Test
    void checkAllowed_differentKeys_trackedIndependently() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        LoginRateLimiter limiter = new LoginRateLimiter(clock, MAX_ATTEMPTS);

        limiter.checkAllowed("1.2.3.4");
        limiter.checkAllowed("1.2.3.4");
        limiter.checkAllowed("1.2.3.4");

        assertThatCode(() -> limiter.checkAllowed("5.6.7.8")).doesNotThrowAnyException();
    }

    @Test
    void checkAllowed_afterWindowElapses_resetsCount() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        LoginRateLimiter limiter = new LoginRateLimiter(clock, MAX_ATTEMPTS);

        limiter.checkAllowed("1.2.3.4");
        limiter.checkAllowed("1.2.3.4");
        limiter.checkAllowed("1.2.3.4");

        clock.advance(Duration.ofMinutes(2));

        assertThatCode(() -> limiter.checkAllowed("1.2.3.4")).doesNotThrowAnyException();
    }

    @Test
    void resolveClientIp_ignoresXForwardedFor_whenRemoteAddrNotTrusted() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        LoginRateLimiter limiter = new LoginRateLimiter(clock, MAX_ATTEMPTS, Set.of());

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("198.51.100.25");
        request.addHeader("X-Forwarded-For", "203.0.113.99");

        assertThat(limiter.resolveClientIp(request)).isEqualTo("198.51.100.25");
    }

    @Test
    void resolveClientIp_usesRightMostUntrustedHop_whenRemoteAddrIsTrustedProxy() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        LoginRateLimiter limiter = new LoginRateLimiter(clock, MAX_ATTEMPTS, Set.of("10.0.0.1", "10.0.0.2"));

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.1");
        // Client spoofed 1.1.1.1 on the left; trusted proxy observed real client 203.0.113.50
        request.addHeader("X-Forwarded-For", "1.1.1.1, 203.0.113.50, 10.0.0.2");

        assertThat(limiter.resolveClientIp(request)).isEqualTo("203.0.113.50");
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            this.instant = this.instant.plus(duration);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
