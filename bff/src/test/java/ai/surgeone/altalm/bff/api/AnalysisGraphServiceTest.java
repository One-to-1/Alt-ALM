package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Summary graphs drawn from ALM's own definition - or refused, with the reason, when that cannot be faithful. */
class AnalysisGraphServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    private final AnalysisService analysis = mock(AnalysisService.class);
    private final AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
    private final GridService grids = mock(GridService.class);
    private final AnalysisGraphService service = new AnalysisGraphService(analysis, metadata, grids);

    private static FieldDescriptor field(String name, String physical, String label) {
        return new FieldDescriptor(name, physical, AlmFieldType.LOOKUP_LIST, label, false, true, false, false,
                false, true, true, true, 0, 0);
    }

    private void item(String subType, String module, AnalysisService.GraphDefinition def) {
        AnalysisService.Item i = new AnalysisService.Item("7", "G", "1", "Graph", subType, module, true, "o", null);
        when(analysis.detail(P, "7")).thenReturn(Optional.of(new AnalysisService.Detail(i, null, def)));
    }

    @Test
    @DisplayName("physical axes map to this project's fields; the grid's own nested group-by does the counting")
    void draws() {
        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_RESPONSIBLE", "BG_STATUS", null, false));
        when(metadata.fields(P, "defect")).thenReturn(List.of(
                field("owner", "BG_RESPONSIBLE", "Assigned To"), field("status", "BG_STATUS", "Status")));
        List<Map<String, Object>> buckets = List.of(Map.of("value", "qa", "size", 3));
        when(grids.groups(P, "defects", "owner,status", null)).thenReturn(buckets);

        AnalysisGraphService.Graph g = service.draw(P, "7");

        assertThat(g.collection()).isEqualTo("defects");
        assertThat(g.x()).isEqualTo(new AnalysisGraphService.Axis("owner", "Assigned To"));
        assertThat(g.groupBy()).isEqualTo(new AnalysisGraphService.Axis("status", "Status"));
        assertThat(g.buckets()).isSameAs(buckets);
    }

    @Test
    @DisplayName("no group-by: one level")
    void oneLevel() {
        item("SummaryGraph", "requirement", new AnalysisService.GraphDefinition("RQ_REQ_STATUS", null, null, false));
        when(metadata.fields(P, "requirement")).thenReturn(List.of(field("status", "RQ_REQ_STATUS", "Status")));
        when(grids.groups(P, "requirements", "status", null)).thenReturn(List.of());
        assertThat(service.draw(P, "7").groupBy()).isNull();
    }

    @Test
    @DisplayName("refused, never approximated: filter, sum, other kinds, unread modules, unknown columns, not groupable")
    void refusals() {
        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, true,
                "[Filter]{  TableName:BUG,  ColumnName:BG_OTHER_TABLE_COL,  LogicalFilter:x,  NO_CASE:  }"));
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("status", "BG_STATUS", "Status")));
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(AnalysisGraphService.Unsupported.class)
                .hasMessageContaining("filters on a column (BG_OTHER_TABLE_COL)");

        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, true,
                "[Filter]{  TableName:BUG,  ColumnName:BG_STATUS,  LogicalFilter:Open];x[1,  NO_CASE:  }"));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("characters");

        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, true, "garbage"));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("form Alt-ALM does not read");

        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, "BG_ACTUAL_FIX_TIME", false));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("counts only");

        item("ProgressGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, false));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("this one is a progress graph");
        assertThat(AnalysisGraphService.kindOf("AgeGraph")).isEqualTo("an age graph");

        item("SummaryGraph", "component", new AnalysisService.GraphDefinition("CO_STATUS", null, null, false));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("components");

        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_USER_99", null, null, false));
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("status", "BG_STATUS", "Status")));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("BG_USER_99").hasMessageContaining("neither");
        verify(grids, never()).groups(any(), anyString(), anyString(), any());

        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, false));
        when(grids.groups(P, "defects", "status", null)).thenThrow(new IllegalArgumentException("not groupable"));
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(AnalysisGraphService.Unsupported.class)
                .hasMessageContaining("not groupable");
    }

    @Test
    @DisplayName("probe 62: the graph's own filter becomes the group-by's query, and is reported with the graph")
    void filtered() {
        item("SummaryGraph", "test-instance", new AnalysisService.GraphDefinition("TC_STATUS", null, null, true,
                "[Filter]{  TableName:TESTCYCL,  ColumnName:TC_STATUS,  LogicalFilter:\"Not Completed\",  "
                        + "VisualFilter:x,  NO_CASE:  }{  TableName:TESTCYCL,  ColumnName:\\00000011\\TC_EXEC_DATE,  "
                        + "SortOrder:1,  NO_CASE:  }"));
        when(metadata.fields(P, "test-instance")).thenReturn(List.of(field("status", "TC_STATUS", "Status")));
        org.mockito.ArgumentCaptor<ai.surgeone.altalm.bff.alm.read.AlmQuery> q =
                org.mockito.ArgumentCaptor.forClass(ai.surgeone.altalm.bff.alm.read.AlmQuery.class);
        when(grids.groups(org.mockito.ArgumentMatchers.eq(P), org.mockito.ArgumentMatchers.eq("test-instances"),
                org.mockito.ArgumentMatchers.eq("status"), q.capture())).thenReturn(List.of());

        AnalysisGraphService.Graph g = service.draw(P, "7");

        assertThat(q.getValue().toQueryString()).isEqualTo("?query={status[%22Not%20Completed%22]}");
        assertThat(g.filters()).containsExactly(new AnalysisGraphService.AppliedFilter("status", "Status",
                "\"Not Completed\""));
    }

    @Test
    @DisplayName("a filter ALM refuses over REST refuses the graph - it is never redrawn unfiltered")
    void refusedFilter() {
        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, true,
                "[Filter]{  TableName:BUG,  ColumnName:BG_STATUS,  LogicalFilter:Today-7,  NO_CASE:  }"));
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("status", "BG_STATUS", "Status")));
        when(grids.groups(any(), anyString(), anyString(), any()))
                .thenThrow(new IllegalArgumentException("ALM rejected the read (HTTP 400): bad query"));
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(AnalysisGraphService.Unsupported.class)
                .hasMessageContaining("would not apply this graph's filter");
    }

    @Test
    @DisplayName("probe 63: a related record's column counts through its alias - test-instance by the test's owner")
    void relatedAxis() {
        item("SummaryGraph", "test-instance", new AnalysisService.GraphDefinition("TS_RESPONSIBLE", "TC_STATUS", null,
                false));
        when(metadata.fields(P, "test-instance")).thenReturn(List.of(field("status", "TC_STATUS", "Status")));
        when(metadata.fields(P, "test")).thenReturn(List.of(field("owner", "TS_RESPONSIBLE", "Designer")));
        // Live shape: two aliases of the one relation to the test.
        when(grids.crossFilters(P, "test-instances")).thenReturn(List.of(
                new GridDto.CrossFilter("realized-by-test", "Test Instance to Test", "test", List.of()),
                new GridDto.CrossFilter("test", "Test Instance to Test", "test", List.of())));
        when(grids.groups(P, "test-instances", "test.owner,status", null)).thenReturn(List.of());

        AnalysisGraphService.Graph g = service.draw(P, "7");

        assertThat(g.x()).isEqualTo(new AnalysisGraphService.Axis("test.owner", "Designer (test)"));
        assertThat(g.groupBy().name()).isEqualTo("status");
    }

    @Test
    @DisplayName("a column two DIFFERENT related records have is refused, not guessed")
    void ambiguousRelated() {
        item("SummaryGraph", "run", new AnalysisService.GraphDefinition("XX_OWNER", null, null, false));
        when(metadata.fields(P, "run")).thenReturn(List.of());
        when(metadata.fields(P, "test")).thenReturn(List.of(field("owner", "XX_OWNER", "Designer")));
        when(metadata.fields(P, "test-set")).thenReturn(List.of(field("owner", "XX_OWNER", "Owner")));
        when(grids.crossFilters(P, "runs")).thenReturn(List.of(
                new GridDto.CrossFilter("test", "Test", "test", List.of()),
                new GridDto.CrossFilter("test-set", "Test set", "test-set", List.of())));
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(AnalysisGraphService.Unsupported.class)
                .hasMessageContaining("more than one related record");
    }

    @Test
    @DisplayName("a missing item is not-found, not unsupported")
    void missing() {
        when(analysis.detail(P, "7")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(NoSuchElementException.class);
    }
}
