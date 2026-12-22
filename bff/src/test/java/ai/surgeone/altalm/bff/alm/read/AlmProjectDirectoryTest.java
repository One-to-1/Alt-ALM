package ai.surgeone.altalm.bff.alm.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ALM's own project list, so a project created in ALM needs no config edit (2026-12-21). Invented names. */
class AlmProjectDirectoryTest {

    private static final AlmProjectRef A = new AlmProjectRef("DOM", "ALPHA");
    private static final AlmProjectRef B = new AlmProjectRef("DOM", "BETA");
    private static final AlmProjectRef NEW = new AlmProjectRef("DOM", "GAMMA");

    /** Probe 74's shape: one domain, so "Domain" is an OBJECT, not a one-element array. */
    private static String oneDomain(String... projects) {
        StringBuilder p = new StringBuilder();
        for (String name : projects) {
            p.append(p.isEmpty() ? "" : ",").append("{\"UID\":\"u\",\"Name\":\"").append(name).append("\"}");
        }
        return "{\"Domains\":{\"Domain\":{\"Name\":\"DOM\",\"Projects\":{\"Project\":[" + p + "]}}}}";
    }

    /** A clock the test moves by hand. */
    private static final class Hand extends Clock {
        Instant now = Instant.parse("2026-12-21T10:00:00Z");

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    @DisplayName("parses probe 74's shape: a lone domain is an object, its projects an array")
    void loneDomainIsAnObject() {
        assertThat(AlmProjectDirectory.parse(oneDomain("BETA", "ALPHA"))).containsExactly(A, B);
    }

    @Test
    @DisplayName("parses several domains, and a lone project that is an object too")
    void arraysAndLoneProject() {
        String json = "{\"Domains\":{\"Domain\":[{\"Name\":\"Z\",\"Projects\":{\"Project\":{\"Name\":\"ONE\"}}},"
                + "{\"Name\":\"DOM\",\"Projects\":{\"Project\":[{\"Name\":\"ALPHA\"}]}},{\"Name\":\"EMPTY\"}]}}";
        assertThat(AlmProjectDirectory.parse(json)).containsExactly(A, new AlmProjectRef("Z", "ONE"));
    }

    @Test
    @DisplayName("a body that is not the list is an error, never an empty list that would be cached as 'no projects'")
    void unreadableIsAnError() {
        assertThatThrownBy(() -> AlmProjectDirectory.parse("<html>login</html>"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AlmProjectDirectory.parse("{\"QCRestException\":{}}"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a project created after the last read is found on first ask, not after the cache expires")
    void missRereads() {
        Deque<String> answers = new ArrayDeque<>();
        answers.add(oneDomain("ALPHA", "BETA"));
        answers.add(oneDomain("ALPHA", "BETA", "GAMMA"));
        Hand clock = new Hand();
        var dir = new AlmProjectDirectory(answers::poll, Duration.ofMinutes(5), clock);

        assertThat(dir.projects()).containsExactly(A, B);
        clock.now = clock.now.plus(AlmProjectDirectory.MISS_REFRESH);
        assertThat(dir.contains(NEW)).isTrue();
        assertThat(dir.projects()).contains(NEW);
    }

    @Test
    @DisplayName("asking for a project that does not exist costs at most one re-read per throttle window")
    void missesAreThrottled() {
        AtomicInteger reads = new AtomicInteger();
        Hand clock = new Hand();
        var dir = new AlmProjectDirectory(() -> {
            reads.incrementAndGet();
            return oneDomain("ALPHA");
        }, Duration.ofMinutes(5), clock);

        for (int i = 0; i < 20; i++) {
            assertThat(dir.contains(NEW)).isFalse();
        }
        assertThat(reads).hasValue(1);
        clock.now = clock.now.plus(AlmProjectDirectory.MISS_REFRESH).plusSeconds(1);
        assertThat(dir.contains(NEW)).isFalse();
        assertThat(reads).hasValue(2);
    }

    @Test
    @DisplayName("refreshed when older than its maximum age; a failed read keeps the last list")
    void ageAndFailure() {
        AtomicInteger reads = new AtomicInteger();
        Hand clock = new Hand();
        var dir = new AlmProjectDirectory(() -> {
            if (reads.incrementAndGet() > 1) {
                throw new IllegalStateException("ALM is down");
            }
            return oneDomain("ALPHA", "BETA");
        }, Duration.ofMinutes(5), clock);

        assertThat(dir.projects()).containsExactly(A, B);
        clock.now = clock.now.plus(Duration.ofMinutes(4));
        assertThat(dir.projects()).containsExactly(A, B);
        assertThat(reads).hasValue(1);
        clock.now = clock.now.plus(Duration.ofMinutes(2));
        assertThat(dir.projects()).isEqualTo(Set.of(A, B));
        assertThat(reads).hasValue(2);
    }
}
