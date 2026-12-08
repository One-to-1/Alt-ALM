package ai.surgeone.altalm.bff.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.alm.read.AlmUpstreamErrors;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import ai.surgeone.altalm.bff.generator.GeneratorService;
import ai.surgeone.altalm.bff.generator.run.ManifestLine;
import ai.surgeone.altalm.bff.generator.run.ManifestStore;
import ai.surgeone.altalm.bff.generator.run.RunProgress;
import ai.surgeone.altalm.bff.ota.OtaSidecarClient;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** My Homepage's connection-health card (P7b slice 5). */
class HealthServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");
    private static final AlmProjectRef OTHER = new AlmProjectRef("DOM", "OTHER");

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final AlmSessionPool pool = mock(AlmSessionPool.class);
    private final AlmUpstreamErrors errors = new AlmUpstreamErrors();
    private final OtaSidecarClient sidecar = mock(OtaSidecarClient.class);
    private final ManifestStore manifests = mock(ManifestStore.class);
    private final GeneratorService generator = mock(GeneratorService.class);
    private final HealthService service = new HealthService(entities, pool, errors, sidecar, manifests, generator);

    private static ManifestLine.Header header(String runId, AlmProjectRef project, String startedAt, int total) {
        ManifestLine.Header h = mock(ManifestLine.Header.class);
        when(h.runId()).thenReturn(runId);
        when(h.projectPseudonym()).thenReturn(project.pseudonym());
        when(h.startedAt()).thenReturn(Instant.parse(startedAt));
        when(h.totalRows()).thenReturn(total);
        return h;
    }

    @Test
    @DisplayName("healthy: ALM answered, pool and error counts, add-on up, newest runs first with their state")
    void healthy() {
        when(entities.page(eq(P), eq("releases"), any(AlmQuery.class))).thenReturn(new AlmEntityPage(List.of(), 2));
        when(pool.liveCount()).thenReturn(3);
        when(pool.idleCount()).thenReturn(2);
        when(pool.maxSize()).thenReturn(8);
        errors.record(AlmUpstreamErrors.Kind.WRITE_UNKNOWN, 500);
        when(sidecar.configured()).thenReturn(true);
        when(sidecar.health()).thenReturn(new OtaSidecarClient.Outcome(200,
                "{\"status\":\"UP\",\"bits\":32,\"otaRegistered\":true}"));
        ManifestLine.Header older = header("ALTALM-GEN-a", P, "2026-12-01T10:00:00Z", 11);
        ManifestLine.Header newer = header("ALTALM-GEN-b", OTHER, "2026-12-05T10:00:00Z", 40);
        when(manifests.list()).thenReturn(List.of(older, newer));
        RunProgress done = mock(RunProgress.class);
        when(done.state()).thenReturn(RunProgress.State.FINISHED);
        when(done.done()).thenReturn(11);
        when(generator.status("ALTALM-GEN-a")).thenReturn(done);
        when(generator.status("ALTALM-GEN-b")).thenThrow(new IllegalStateException("unreadable"));

        HealthService.Health h = service.check(P);

        assertThat(h.alm().ok()).isTrue();
        assertThat(h.alm().problem()).isNull();
        assertThat(h.pool()).isEqualTo(new HealthService.Pool(3, 2, 8));
        assertThat(h.upstream().writeUnknown()).isEqualTo(1);
        assertThat(h.upstream().lastKind()).isEqualTo("WRITE_UNKNOWN");
        assertThat(h.upstream().windowMinutes()).isEqualTo(60);
        assertThat(h.sidecar()).isEqualTo(new HealthService.Sidecar(true, true, true, 32));
        assertThat(h.runs()).extracting(HealthService.Run::runId).containsExactly("ALTALM-GEN-b", "ALTALM-GEN-a");
        assertThat(h.runs().get(0).thisProject()).isFalse();
        assertThat(h.runs().get(0).state()).isNull();
        assertThat(h.runs().get(1).thisProject()).isTrue();
        assertThat(h.runs().get(1).state()).isEqualTo("FINISHED");
        assertThat(h.runs().get(1).done()).isEqualTo(11);
    }

    @Test
    @DisplayName("ALM failing is a status, never the exception's text (it can carry the host); no add-on is said so")
    void almDown() {
        when(entities.page(eq(P), eq("releases"), any(AlmQuery.class)))
                .thenThrow(new AlmReadRetry.ReadFailedException("https://secret-host/qcbin failed", 503, null));
        when(sidecar.configured()).thenReturn(false);
        when(manifests.list()).thenReturn(List.of());

        HealthService.Health h = service.check(P);

        assertThat(h.alm().ok()).isFalse();
        assertThat(h.alm().problem()).contains("503").doesNotContain("secret-host");
        assertThat(h.sidecar()).isEqualTo(new HealthService.Sidecar(false, null, null, null));
        assertThat(h.runs()).isEmpty();

        when(entities.page(eq(P), eq("releases"), any(AlmQuery.class)))
                .thenThrow(new IllegalStateException("connect to secret-host refused"));
        assertThat(service.check(P).alm().problem()).contains("IllegalStateException").doesNotContain("secret-host");
    }

    @Test
    @DisplayName("an unenrolled project is refused like every other card; an unreachable add-on is down, not absent")
    void refusedAndSidecarDown() {
        when(entities.page(eq(P), eq("releases"), any(AlmQuery.class)))
                .thenThrow(new AlmAccessPolicy.AccessDeniedException("no"));
        assertThatThrownBy(() -> service.check(P)).isInstanceOf(AlmAccessPolicy.AccessDeniedException.class);

        when(entities.page(eq(OTHER), eq("releases"), any(AlmQuery.class)))
                .thenReturn(new AlmEntityPage(List.of(), 0));
        when(sidecar.configured()).thenReturn(true);
        when(sidecar.health()).thenReturn(new OtaSidecarClient.Outcome(0, ""));
        when(manifests.list()).thenThrow(new UncheckedIOException(new IOException("x")));
        HealthService.Health h = service.check(OTHER);
        assertThat(h.sidecar()).isEqualTo(new HealthService.Sidecar(true, false, null, null));
        assertThat(h.runsProblem()).isNotNull();
    }
}
