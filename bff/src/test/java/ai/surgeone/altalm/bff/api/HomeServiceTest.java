package ai.surgeone.altalm.bff.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** My Homepage's census (P7b, probe 69): one one-row read per collection, its TotalResults the count. */
class HomeServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
    private final HomeService service = new HomeService(entities, metadata);

    @Test
    @DisplayName("every census collection is counted from TotalResults, in display order")
    void countsEveryCollection() {
        when(entities.page(eq(P), anyString(), any(AlmQuery.class))).thenAnswer(inv -> {
            String collection = inv.getArgument(1);
            return new AlmEntityPage(List.of(), collection.length());
        });

        HomeService.Census census = service.census(P);

        assertThat(census.project()).isEqualTo("DOM/PROJ");
        assertThat(census.counts().keySet()).containsExactlyElementsOf(HomeService.CENSUS);
        assertThat(census.counts().get("requirements")).isEqualTo("requirements".length());
        assertThat(census.errors()).isEmpty();
        assertThat(census.readAt()).endsWith("Z");
    }

    @Test
    @DisplayName("⚠️ asks for ONE row, never zero: page-size=0 reports TotalResults=0 on a full collection (probe 15)")
    void asksForOneRow() {
        ArgumentCaptor<AlmQuery> query = ArgumentCaptor.forClass(AlmQuery.class);
        when(entities.page(eq(P), eq("defects"), query.capture())).thenReturn(new AlmEntityPage(List.of(), 3));
        when(entities.page(eq(P), any(), any(AlmQuery.class))).thenReturn(new AlmEntityPage(List.of(), 3));
        when(entities.page(eq(P), eq("defects"), query.capture())).thenReturn(new AlmEntityPage(List.of(), 3));

        service.census(P);

        assertThat(query.getValue().toQueryString()).contains("page-size=1").doesNotContain("page-size=0");
    }

    @Test
    @DisplayName("an unreadable collection is reported, not counted as zero")
    void failureIsNotZero() {
        when(entities.page(eq(P), anyString(), any(AlmQuery.class))).thenReturn(new AlmEntityPage(List.of(), 5));
        when(entities.page(eq(P), eq("req-traces"), any(AlmQuery.class)))
                .thenThrow(new IllegalStateException("ALM answered 500"));

        HomeService.Census census = service.census(P);

        assertThat(census.counts()).doesNotContainKey("req-traces");
        assertThat(census.errors()).containsEntry("req-traces", "ALM answered 500");
        assertThat(census.counts()).containsEntry("requirements", 5);
    }

    @Test
    @DisplayName("a project that is not enrolled is refused as a whole (403), not as thirteen gaps")
    void unenrolledIsRefused() {
        when(entities.page(eq(P), anyString(), any(AlmQuery.class)))
                .thenThrow(new AlmAccessPolicy.AccessDeniedException("not enrolled"));

        assertThatThrownBy(() -> service.census(P)).isInstanceOf(AlmAccessPolicy.AccessDeniedException.class);
    }

    private static AlmEntityPage.AlmEntity row(String... kv) {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            fields.put(kv[i], kv[i + 1] == null ? List.of() : List.of(kv[i + 1]));
        }
        return new AlmEntityPage.AlmEntity("x", fields, 0, "Success", "");
    }

    @Test
    @DisplayName("a marker keeps ids and the newest last-modified, and the ids AT that second")
    void markerKeepsIdsAndTheNewestStamp() {
        when(entities.pageAll(eq(P), anyString(), any(AlmQuery.class), anyInt())).thenReturn(List.of());
        when(entities.pageAll(eq(P), eq("defects"), any(AlmQuery.class), anyInt())).thenReturn(List.of(
                row("id", "1", "last-modified", "2026-12-01 10:00:00"),
                row("id", "2", "last-modified", "2026-12-03 09:15:00"),
                row("id", "3", "last-modified", "2026-12-03 09:15:00")));

        HomeService.Mark defects = service.marker(P).collections().stream()
                .filter(m -> m.collection().equals("defects")).findFirst().orElseThrow();

        assertThat(defects.mark()).isEqualTo("2026-12-03 09:15:00");
        assertThat(defects.atMark()).containsExactly("2", "3");
        assertThat(defects.ids()).containsExactly("1", "2", "3");
        assertThat(defects.tracksModified()).isTrue();
    }

    @Test
    @DisplayName("⚠️ probe 69: rows without any last-modified mean the collection cannot show changes, only adds/deletes")
    void untrackedCollection() {
        when(entities.pageAll(eq(P), anyString(), any(AlmQuery.class), anyInt())).thenReturn(List.of());
        when(entities.pageAll(eq(P), eq("req-traces"), any(AlmQuery.class), anyInt()))
                .thenReturn(List.of(row("id", "7", "last-modified", null), row("id", "8", "last-modified", "")));

        HomeService.Mark traces = service.marker(P).collections().stream()
                .filter(m -> m.collection().equals("req-traces")).findFirst().orElseThrow();

        assertThat(traces.tracksModified()).isFalse();
        assertThat(traces.mark()).isNull();
        assertThat(traces.ids()).containsExactly("7", "8");
    }

    @Test
    @DisplayName("changes since T is ALM's own >= comparison on last-modified, newest first, quoted and encoded")
    void changesQuery() {
        ArgumentCaptor<AlmQuery> query = ArgumentCaptor.forClass(AlmQuery.class);
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("name")));
        when(entities.page(eq(P), eq("defects"), query.capture()))
                .thenReturn(new AlmEntityPage(List.of(row("id", "2", "name", "Crash", "last-modified",
                        "2026-12-03 09:15:00")), 1));

        HomeService.Changes changes = service.changes(P, "defects", "2026-12-03 09:00:00");

        String qs = query.getValue().toQueryString();
        assertThat(qs).contains("query={last-modified[%3E%3D%222026-12-03%2009%3A00%3A00%22]}");
        assertThat(qs).contains("order-by={last-modified[DESC]}").contains("fields=id,name,last-modified");
        assertThat(changes.rows()).extracting(HomeService.Change::name).containsExactly("Crash");
    }

    @Test
    @DisplayName("a since value that is not ALM's timestamp grammar is refused before any read")
    void badSince() {
        assertThatThrownBy(() -> service.changes(P, "defects", "2026-12-03T09:00")).isInstanceOf(
                IllegalArgumentException.class);
        assertThatThrownBy(() -> service.changes(P, "users", "2026-12-03 09:00:00")).isInstanceOf(
                IllegalArgumentException.class);
    }

    @Test
    @DisplayName("an entity without a name field is asked only for id and last-modified")
    void unnamedEntity() {
        ArgumentCaptor<AlmQuery> query = ArgumentCaptor.forClass(AlmQuery.class);
        when(metadata.fields(P, "defect-link")).thenReturn(List.of(field("id"), field("last-modified")));
        when(entities.page(eq(P), eq("defect-links"), query.capture())).thenReturn(new AlmEntityPage(List.of(), 0));

        service.changes(P, "defect-links", "2026-12-03 09:00:00");

        assertThat(query.getValue().toQueryString()).contains("fields=id,last-modified&").doesNotContain("name");
    }

    private static FieldDescriptor field(String name) {
        return new FieldDescriptor(name, "X_" + name, ai.surgeone.altalm.bff.alm.metadata.AlmFieldType.STRING, name,
                false, true, false, false, false, true, true, true, 0, 255);
    }
}
