package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Dashboard View over REST (probe 65): folders and pages, and a page's cells by row and column. */
class DashboardServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final DashboardService service = new DashboardService(entities);

    private static AlmEntityPage.AlmEntity row(String type, String... kv) {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            fields.put(kv[i], List.of(kv[i + 1]));
        }
        return new AlmEntityPage.AlmEntity(type, fields, 0, "Success", "");
    }

    private static AlmEntityPage page(AlmEntityPage.AlmEntity... rows) {
        return new AlmEntityPage(List.of(rows), rows.length);
    }

    private static AlmEntityPage.AlmEntity cell(String id, String item, int r, int c) {
        return row("dashboard-page-item", "id", id, "parent-id", "1001", "analysis-item-id", item,
                "position-row", String.valueOf(r), "position-column", String.valueOf(c), "width", "1", "height", "1");
    }

    @Test
    @DisplayName("the tree is dashboard-folders and dashboard-pages, with ALM's logical names kept")
    void tree() {
        when(entities.pageAll(eq(P), eq("dashboard-folders"), any(AlmQuery.class), anyInt()))
                .thenReturn(List.of(row("dashboard-folder", "id", "1001", "name", "Public", "parent-id", "-1",
                        "public", "Y", "logical-name", "hp.analysis.public")));
        when(entities.pageAll(eq(P), eq("dashboard-pages"), any(AlmQuery.class), anyInt()))
                .thenReturn(List.of(row("dashboard-page", "id", "1001", "name", "Health", "title", "Health report",
                        "parent-id", "1001", "public", "Y")));

        DashboardService.Tree t = service.tree(P);

        assertThat(t.folders()).containsExactly(
                new AnalysisService.Folder("1001", "Public", "-1", true, null, "hp.analysis.public"));
        assertThat(t.pages()).containsExactly(
                new DashboardService.Page("1001", "Health", "Health report", "1001", true, null, null));
    }

    @Test
    @DisplayName("a page's cells come back in reading order, named from the analysis items they show")
    void cells() {
        when(entities.page(eq(P), eq("dashboard-pages"), any(AlmQuery.class)))
                .thenReturn(page(row("dashboard-page", "id", "1001", "name", "Health", "description", "<p>x</p>")));
        // ALM's order is not the grid's: the BFF sorts by row, then column.
        when(entities.dashboardPageItems(P, "1001")).thenReturn(page(
                cell("1004", "14", 1, 1), cell("1001", "11", 0, 0), cell("1003", "13", 1, 0), cell("1002", "12", 0, 1)));
        when(entities.page(eq(P), eq("analysis-items"), any(AlmQuery.class))).thenReturn(page(
                row("analysis-item", "id", "11", "name", "Age", "sub-type", "AgeGraph"),
                row("analysis-item", "id", "12", "name", "By status", "sub-type", "SummaryGraph"),
                row("analysis-item", "id", "14", "name", "Trend", "sub-type", "TrendGraph")));

        DashboardService.PageDetail d = service.page(P, "1001").orElseThrow();

        assertThat(d.page().name()).isEqualTo("Health");
        assertThat(d.description()).isEqualTo("<p>x</p>");
        assertThat(d.cells()).extracting(DashboardService.Cell::id).containsExactly("1001", "1002", "1003", "1004");
        assertThat(d.cells().get(1)).isEqualTo(
                new DashboardService.Cell("1002", "12", 0, 1, 1, 1, "By status", "SummaryGraph"));
        // An item the lookup did not return (deleted, or someone's private one) keeps its cell, unnamed.
        assertThat(d.cells().get(2).name()).isNull();
        assertThat(d.cells().get(2).analysisItemId()).isEqualTo("13");
    }

    @Test
    @DisplayName("the analysis-item lookup is one id[a OR b] read per 50 ids - never one unbounded query")
    void lookupChunks() {
        when(entities.page(eq(P), eq("dashboard-pages"), any(AlmQuery.class)))
                .thenReturn(page(row("dashboard-page", "id", "1001")));
        List<AlmEntityPage.AlmEntity> many = new ArrayList<>();
        for (int i = 1; i <= 120; i++) {
            many.add(cell(String.valueOf(2000 + i), String.valueOf(i), i, 0));
        }
        when(entities.dashboardPageItems(P, "1001")).thenReturn(new AlmEntityPage(many, many.size()));
        when(entities.page(eq(P), eq("analysis-items"), any(AlmQuery.class))).thenReturn(page());

        assertThat(service.page(P, "1001").orElseThrow().cells()).hasSize(120);

        ArgumentCaptor<AlmQuery> q = ArgumentCaptor.forClass(AlmQuery.class);
        verify(entities, times(3)).page(eq(P), eq("analysis-items"), q.capture());
        assertThat(q.getAllValues().getFirst().toQueryString()).contains("%20OR%20");
    }

    @Test
    @DisplayName("a page with no cells asks nothing of analysis-items; a missing page is empty")
    void emptyAndMissing() {
        when(entities.page(eq(P), eq("dashboard-pages"), argThat(q -> q.toQueryString().contains("1001"))))
                .thenReturn(page(row("dashboard-page", "id", "1001")));
        when(entities.page(eq(P), eq("dashboard-pages"), argThat(q -> q.toQueryString().contains("1002"))))
                .thenReturn(page());
        when(entities.dashboardPageItems(P, "1001")).thenReturn(page());

        assertThat(service.page(P, "1001").orElseThrow().cells()).isEmpty();
        assertThat(service.page(P, "1002")).isEmpty();
        verify(entities, never()).page(eq(P), eq("analysis-items"), any(AlmQuery.class));
        verify(entities, never()).dashboardPageItems(P, "1002");
    }

    @Test
    @DisplayName("a page id is a number before it reaches a URL")
    void badId() {
        assertThatThrownBy(() -> service.page(P, "1/../x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.page(P, "0")).isInstanceOf(IllegalArgumentException.class);
    }
}
