package ai.surgeone.altalm.bff.alm.session;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.alm.write.AlmEntityBody;
import ai.surgeone.altalm.bff.alm.write.AlmFieldResolver;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient;
import ai.surgeone.altalm.bff.alm.write.AlmWriteOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * A session ALM has stopped accepting must leave the pool (2026-12-01, live): after a few idle hours
 * one of two pooled sessions answered every read with 403 "Token invalid! Please re-authenticate.",
 * and because reads RELEASED it, the grid failed on every other request until the BFF restarted.
 */
class AlmDeadSessionTest {

    private static final AlmCredentials CREDENTIALS = new AlmCredentials(
            "https://alm.example.invalid/qcbin", "key", "secret", "DOMAIN", "SANDBOX");
    private static final AlmProjectRef SANDBOX = new AlmProjectRef("DOMAIN", "SANDBOX");
    private static final String BASE = "https://alm.example.invalid/qcbin/rest/domains/DOMAIN/projects/SANDBOX";
    private static final String TOKEN_INVALID = "{\"Id\":\"qccore.general-error\",\"Title\":\"Token invalid! "
            + "Please re-authenticate.\",\"ExceptionProperties\":null,\"StackTrace\":null}";
    private static final String EMPTY_PAGE = "{\"entities\":[],\"TotalResults\":0}";

    private RestClient.Builder builder;
    private MockRestServiceServer server;
    private AlmSessionPool pool;
    private AtomicInteger opened;

    @BeforeEach
    void setUp() {
        builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(false).build();
        opened = new AtomicInteger();
        pool = new AlmSessionPool(2, Duration.ofMinutes(60),
                () -> new AlmSession(Map.of("QCSession", "s" + opened.incrementAndGet()), "xsrf", Instant.now()),
                session -> { });
    }

    private AlmEntityClient reads() {
        return new AlmEntityClient(builder.build(), CREDENTIALS, pool, AlmAccessPolicy.sandboxOnly(CREDENTIALS),
                new AlmReadRetry(3, Duration.ZERO), Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("401, and 403 'Token invalid' are dead sessions; a permission 403 and a 404 are not")
    void whatCountsAsDead() {
        assertThat(AlmDeadSession.answered(401, null)).isTrue();
        assertThat(AlmDeadSession.answered(403, TOKEN_INVALID)).isTrue();
        assertThat(AlmDeadSession.answered(403, "{\"Id\":\"qccore.forbidden\",\"Title\":\"no permission\"}"))
                .as("a 403 is otherwise a PERMISSION answer (probe 11) - dropping for it would only churn logins")
                .isFalse();
        assertThat(AlmDeadSession.answered(403, null)).isFalse();
        assertThat(AlmDeadSession.answered(404, TOKEN_INVALID)).isFalse();
    }

    @Test
    @DisplayName("a read on a dead session drops it and succeeds on a fresh one, instead of failing every other request")
    void readRecoversOnAFreshSession() {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + "/requirements")))
                .andExpect(header("Cookie", org.hamcrest.Matchers.containsString("QCSession=s1")))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(TOKEN_INVALID));
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + "/requirements")))
                .andExpect(header("Cookie", org.hamcrest.Matchers.containsString("QCSession=s2")))
                .andRespond(withSuccess(EMPTY_PAGE, MediaType.APPLICATION_JSON));

        var page = reads().page(SANDBOX, "requirements", AlmQuery.none());

        server.verify();
        assertThat(page.entities()).isEmpty();
        assertThat(opened).as("the dead session was replaced, not reused").hasValue(2);
        assertThat(pool.liveCount()).as("the dead one's slot is free; only the fresh one is held").isEqualTo(1);
        assertThat(pool.idleCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("a permission 403 is reported as before, and its session goes back to the pool")
    void permissionRefusalKeepsTheSession() {
        server.expect(ExpectedCount.once(), requestTo(org.hamcrest.Matchers.startsWith(BASE + "/requirements")))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"Id\":\"qccore.forbidden\",\"Title\":\"no permission\"}"));

        assertThatThrownBy(() -> reads().page(SANDBOX, "requirements", AlmQuery.none()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HTTP 403");
        server.verify();
        assertThat(opened).hasValue(1);
        assertThat(pool.idleCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("a metadata read on a dead session also drops it and asks once more on a fresh one")
    void metadataRecoversOnAFreshSession() {
        String users = BASE + "/customization/users";
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(users)))
                .andExpect(header("Cookie", org.hamcrest.Matchers.containsString("QCSession=s1")))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(TOKEN_INVALID));
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(users)))
                .andExpect(header("Cookie", org.hamcrest.Matchers.containsString("QCSession=s2")))
                .andRespond(withSuccess("{\"users\":[]}", MediaType.APPLICATION_JSON));

        new ai.surgeone.altalm.bff.alm.metadata.AlmMetadataClient(builder.build(), CREDENTIALS, pool,
                Duration.ofSeconds(5)).fetchUsers(SANDBOX);

        server.verify();
        assertThat(opened).hasValue(2);
        assertThat(pool.liveCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("a write on a 403 'Token invalid' session is REJECTED, never retried, and the session dropped")
    void writeDropsButNeverRetries() {
        server.expect(ExpectedCount.once(), requestTo(BASE + "/requirements"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(TOKEN_INVALID));

        var result = new AlmWriteClient(builder.build(), CREDENTIALS, pool, AlmAccessPolicy.sandboxOnly(CREDENTIALS),
                AlmFieldResolver.none(), Duration.ofSeconds(5))
                .create(SANDBOX, "requirements", AlmEntityBody.of("requirement").set("name", "x"));

        server.verify();
        assertThat(result.outcome()).isEqualTo(AlmWriteOutcome.REJECTED);
        assertThat(pool.liveCount()).isZero();
        assertThat(pool.idleCount()).isZero();
    }
}
