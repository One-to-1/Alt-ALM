package ai.surgeone.altalm.bff.alm.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The health card's record of bad answers from ALM: counts within a window, the newest of any age. */
class AlmUpstreamErrorsTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-08T10:00:00Z"));
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };

    @Test
    @DisplayName("counts only the window, keeps the newest event of any age")
    void windowAndLast() {
        AlmUpstreamErrors errors = new AlmUpstreamErrors(clock);
        errors.record(AlmUpstreamErrors.Kind.READ_5XX, 500);
        now.set(now.get().plus(Duration.ofMinutes(90)));
        errors.record(AlmUpstreamErrors.Kind.WRITE_UNKNOWN, 502);
        errors.record(AlmUpstreamErrors.Kind.WRITE_UNKNOWN, 0);

        AlmUpstreamErrors.Summary s = errors.summary(Duration.ofHours(1));
        assertThat(s.counts().get(AlmUpstreamErrors.Kind.READ_5XX)).isZero();
        assertThat(s.counts().get(AlmUpstreamErrors.Kind.WRITE_UNKNOWN)).isEqualTo(2);
        assertThat(s.counts().get(AlmUpstreamErrors.Kind.READ_FAILED)).isZero();
        assertThat(s.last().kind()).isEqualTo(AlmUpstreamErrors.Kind.WRITE_UNKNOWN);
        assertThat(s.last().status()).isZero();
    }

    @Test
    @DisplayName("is bounded: the oldest events fall off")
    void bounded() {
        AlmUpstreamErrors errors = new AlmUpstreamErrors(clock);
        for (int i = 0; i < AlmUpstreamErrors.CAPACITY + 50; i++) {
            errors.record(AlmUpstreamErrors.Kind.READ_5XX, 500);
        }
        assertThat(errors.summary(Duration.ofHours(1)).counts().get(AlmUpstreamErrors.Kind.READ_5XX))
                .isEqualTo(AlmUpstreamErrors.CAPACITY);
    }

    @Test
    @DisplayName("the read retry reports each 5xx, each dead session, and the read it gave up on")
    void readRetryReports() {
        AlmUpstreamErrors errors = new AlmUpstreamErrors(clock);
        AlmReadRetry retry = new AlmReadRetry(3, Duration.ZERO, d -> { }, errors);
        int[] calls = {0};
        assertThat(retry.call(() -> {
            if (calls[0]++ == 0) {
                throw new AlmReadRetry.Transient5xx(503);
            }
            return "ok";
        })).isEqualTo("ok");
        assertThatThrownBy(() -> retry.call(() -> {
            throw new AlmReadRetry.StaleSession(403);
        })).isInstanceOf(AlmReadRetry.ReadFailedException.class);

        AlmUpstreamErrors.Summary s = errors.summary(Duration.ofHours(1));
        assertThat(s.counts().get(AlmUpstreamErrors.Kind.READ_5XX)).isEqualTo(1);
        assertThat(s.counts().get(AlmUpstreamErrors.Kind.SESSION_DROPPED)).isEqualTo(3);
        assertThat(s.counts().get(AlmUpstreamErrors.Kind.READ_FAILED)).isEqualTo(1);
        assertThat(s.last().status()).isEqualTo(403);
    }
}
