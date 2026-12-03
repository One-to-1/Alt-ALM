package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.ota.OtaSidecarClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** #108 over the OTA sidecar (probe 59): ALM's order kept, names from one REST read, every failure distinct. */
class SimilarDefectsServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    private final OtaSidecarClient sidecar = mock(OtaSidecarClient.class);
    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final AlmAccessPolicy access = mock(AlmAccessPolicy.class);
    private final SimilarDefectsService service = new SimilarDefectsService(sidecar, entities, access);

    private static AlmEntityPage.AlmEntity defect(String id, String name) {
        return new AlmEntityPage.AlmEntity("defect",
                Map.of("id", List.of(id), "name", List.of(name), "status", List.of("Open"), "severity", List.of("2-Medium")),
                0, "Success", "");
    }

    @Test
    @DisplayName("keeps ALM's order, names each match, and keeps an id REST did not return")
    void ordered() {
        when(sidecar.configured()).thenReturn(true);
        when(sidecar.similarDefects(P, "4", null, 50))
                .thenReturn(new OtaSidecarClient.Outcome(200, "{\"ratio\":50,\"ids\":[\"24\",\"5\",\"7\"]}"));
        // REST answers in its own order, and without 7.
        when(entities.page(eq(P), eq("defects"), any(AlmQuery.class)))
                .thenReturn(new AlmEntityPage(List.of(defect("5", "B"), defect("24", "A")), 2));

        SimilarDefectsService.Result r = service.find(P, "4", null, 50);

        assertThat(r.total()).isEqualTo(3);
        assertThat(r.items()).extracting(SimilarDefectsService.Item::id).containsExactly("24", "5", "7");
        assertThat(r.items()).extracting(SimilarDefectsService.Item::name).containsExactly("A", "B", null);
        ArgumentCaptor<AlmQuery> q = ArgumentCaptor.forClass(AlmQuery.class);
        verify(entities).page(eq(P), eq("defects"), q.capture());
        assertThat(q.getValue().toString()).contains("24").contains("5").contains("7");
    }

    @Test
    @DisplayName("no match: no REST read at all")
    void none() {
        when(sidecar.configured()).thenReturn(true);
        when(sidecar.similarDefects(P, null, "login fails", 90))
                .thenReturn(new OtaSidecarClient.Outcome(200, "{\"ratio\":90,\"ids\":[]}"));
        assertThat(service.find(P, null, "  login fails ", 90).items()).isEmpty();
        verifyNoInteractions(entities);
    }

    @Test
    @DisplayName("more than a screenful: the total is kept, the list is cut to the first 50")
    void capped() {
        when(sidecar.configured()).thenReturn(true);
        StringBuilder ids = new StringBuilder();
        for (int i = 1; i <= 70; i++) {
            ids.append(i == 1 ? "" : ",").append('"').append(i).append('"');
        }
        when(sidecar.similarDefects(P, null, "x", 10))
                .thenReturn(new OtaSidecarClient.Outcome(200, "{\"ratio\":10,\"ids\":[" + ids + "]}"));
        when(entities.page(eq(P), eq("defects"), any(AlmQuery.class))).thenReturn(new AlmEntityPage(List.of(), 0));
        SimilarDefectsService.Result r = service.find(P, null, "x", 10);
        assertThat(r.total()).isEqualTo(70);
        assertThat(r.items()).hasSize(SimilarDefectsService.MAX_ITEMS);
    }

    @Test
    @DisplayName("refusals: bad input before anything; not enrolled before the sidecar; no / dead sidecar; OTA error")
    void refusals() {
        assertThatThrownBy(() -> service.find(P, "4", "x", 50)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.find(P, null, null, 50)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.find(P, "4 OR 5", null, 50)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.find(P, "4", null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.find(P, null, " ", 50)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(sidecar);

        doThrow(new AlmAccessPolicy.AccessDeniedException("no")).when(access).checkRead(P);
        assertThatThrownBy(() -> service.find(P, "4", null, 50)).isInstanceOf(AlmAccessPolicy.AccessDeniedException.class);
        verify(sidecar, never()).similarDefects(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("no sidecar is 503 not-configured, a silent one 503 unreachable, an OTA error 502 with its body")
    void sidecarStates() {
        assertThatThrownBy(() -> service.find(P, "4", null, 50))
                .isInstanceOfSatisfying(SimilarDefectsService.Unavailable.class,
                        e -> assertThat(e.code()).isEqualTo("ota-sidecar-not-configured"));
        when(sidecar.configured()).thenReturn(true);
        when(sidecar.similarDefects(P, "4", null, 50))
                .thenReturn(new OtaSidecarClient.Outcome(0, ""))
                .thenReturn(new OtaSidecarClient.Outcome(502, "{\"error\":\"ota-failed\"}"));
        assertThatThrownBy(() -> service.find(P, "4", null, 50))
                .isInstanceOfSatisfying(SimilarDefectsService.Unavailable.class,
                        e -> assertThat(e.code()).isEqualTo("ota-sidecar-unreachable"));
        assertThatThrownBy(() -> service.find(P, "4", null, 50))
                .isInstanceOfSatisfying(SimilarDefectsService.Failed.class,
                        e -> assertThat(e.body()).contains("ota-failed"));
    }
}
