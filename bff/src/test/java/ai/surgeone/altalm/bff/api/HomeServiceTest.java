package ai.surgeone.altalm.bff.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** My Homepage's census (P7b, probe 69): one one-row read per collection, its TotalResults the count. */
class HomeServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final HomeService service = new HomeService(entities);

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
}
