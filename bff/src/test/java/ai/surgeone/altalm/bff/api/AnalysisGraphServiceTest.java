package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.ota.OtaSidecarClient;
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
    private final OtaSidecarClient ota = mock(OtaSidecarClient.class);
    private final AnalysisGraphService service = new AnalysisGraphService(analysis, metadata, grids, ota) {
        @Override
        java.time.LocalDate today() {
            return TODAY;
        }
    };

    private static final java.time.LocalDate TODAY = java.time.LocalDate.of(2026, 12, 3);

    /** A Progress/Trend definition as the sandbox stores one (probe 65): "Last 7 Day", Auto, Regular. */
    private static AnalysisService.GraphDefinition timeDef(String groupBy, Map<String, String> overrides) {
        Map<String, String> a = new java.util.HashMap<>(Map.of("TimeResolution", "Auto", "DisplayOptions", "Regular",
                "DateRange.PeriodType", "Last", "DateRange.LastCount", "7", "DateRange.LastInterval", "Day"));
        a.putAll(overrides);
        return new AnalysisService.GraphDefinition(null, groupBy, null, false, null, a);
    }

    /** Three days ending today, shaped as GraphBuilder returned them (probe 66): "0", "*1", "2". */
    private static final String TIME_JSON = "{\"startDate\":\"2026-12-01\",\"columns\":[\"Failed\",\"Passed\"],"
            + "\"rows\":[{\"name\":\"0\",\"cells\":[1,2]},{\"name\":\"*1\",\"cells\":[1,3]},"
            + "{\"name\":\"2\",\"cells\":[0,4]}],\"total\":11}";

    /** An Age graph definition as the sandbox stores one (probe 65): AgeGrouping and MaxAge on the root. */
    private static AnalysisService.GraphDefinition ageDef(String groupBy, String grouping, String maxAge, String frec) {
        return new AnalysisService.GraphDefinition(null, groupBy, null, frec != null, frec,
                Map.of("AgeGrouping", grouping, "MaxAge", maxAge));
    }

    /** The sidecar's answer, shaped as BugFactory.BuildAgeGraph returned it on the sandbox (probe 66). */
    private static final String AGE_JSON = "{\"columns\":[\"3-High\",\"5-Urgent\"],\"rows\":["
            + "{\"name\":\"2D\",\"cells\":[2,0]},{\"name\":\"2W\",\"cells\":[0,1]},"
            + "{\"name\":\"4M\",\"cells\":[1,0]}],\"total\":4}";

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

        item("KPIGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, false));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("Only summary graphs");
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
    @DisplayName("probe 66: an Age graph is ALM's own, built over OTA - periods in ALM's order, split by the group-by")
    void ageDrawn() {
        item("AgeGraph", "defect", ageDef("BG_SEVERITY", "All", "0", null));
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("severity", "BG_SEVERITY", "Severity")));
        when(ota.configured()).thenReturn(true);
        when(ota.ageGraph(P, "BG_SEVERITY", Map.of())).thenReturn(new OtaSidecarClient.Outcome(200, AGE_JSON));

        AnalysisGraphService.Graph g = service.draw(P, "7");

        assertThat(g.collection()).isEqualTo("defects");
        assertThat(g.x()).isEqualTo(new AnalysisGraphService.Axis("age", "Age"));
        assertThat(g.groupBy()).isEqualTo(new AnalysisGraphService.Axis("severity", "Severity"));
        assertThat(g.note()).isNull();
        assertThat(g.buckets()).extracting(b -> b.get("label")).containsExactly("2D", "2W", "4M");
        assertThat(g.buckets()).extracting(b -> b.get("size")).containsExactly(2L, 1L, 1L);
        // A zero cell is not a series member of that period.
        assertThat((List<?>) g.buckets().getFirst().get("children")).hasSize(1);
    }

    @Test
    @DisplayName("an age-grouping preset is drawn as ALM's ungrouped periods, and the chart says so")
    void ageGroupingNoted() {
        item("AgeGraph", "defect", ageDef(null, "SixMonth", "0",
                "[Filter]{  TableName:BUG,  ColumnName:BG_SEVERITY,  LogicalFilter:\"3-High\",  VisualFilter:x,  NO_CASE:  }"));
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("severity", "BG_SEVERITY", "Severity")));
        when(ota.configured()).thenReturn(true);
        when(ota.ageGraph(P, null, Map.of("BG_SEVERITY", "\"3-High\"")))
                .thenReturn(new OtaSidecarClient.Outcome(200, AGE_JSON.replace("3-High\",\"5-Urgent", "<Total>")
                        .replace("[2,0]", "[2]").replace("[0,1]", "[1]").replace("[1,0]", "[1]")));

        AnalysisGraphService.Graph g = service.draw(P, "7");

        assertThat(g.groupBy()).isNull();
        assertThat(g.note()).contains("at 6 months").contains("ungrouped");
        assertThat(g.filters()).containsExactly(
                new AnalysisGraphService.AppliedFilter("severity", "Severity", "\"3-High\""));
        assertThat((List<?>) g.buckets().getFirst().get("children")).isEmpty();
    }

    @Test
    @DisplayName("an Age graph is refused, with the reason, without a sidecar, with a max age, or when OTA fails")
    void ageRefused() {
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("severity", "BG_SEVERITY", "Severity")));

        item("AgeGraph", "defect", ageDef(null, "All", "0", null));
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(AnalysisGraphService.Unsupported.class)
                .hasMessageContaining("OTA sidecar");

        when(ota.configured()).thenReturn(true);
        item("AgeGraph", "defect", ageDef(null, "All", "30", null));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("older than 30 days");

        item("AgeGraph", "defect", ageDef(null, "All", "0", null));
        when(ota.ageGraph(P, null, Map.of())).thenReturn(new OtaSidecarClient.Outcome(0, ""));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("not answering");
        when(ota.ageGraph(P, null, Map.of())).thenReturn(new OtaSidecarClient.Outcome(502, "{}"));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("could not build");

        verify(grids, never()).groups(any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("probe 66: a Progress graph is ALM's own over OTA - a day per row from its start, every series kept")
    void progressDrawn() {
        item("ProgressGraph", "test-instance", timeDef("TC_STATUS", Map.of()));
        when(metadata.fields(P, "test-instance")).thenReturn(List.of(field("status", "TC_STATUS", "Status")));
        when(ota.configured()).thenReturn(true);
        when(ota.timeGraph(P, "progress", "test-instance", "TC_STATUS", TODAY.minusDays(7), Map.of()))
                .thenReturn(new OtaSidecarClient.Outcome(200, TIME_JSON));

        AnalysisGraphService.Graph g = service.draw(P, "7");

        assertThat(g.kind()).isEqualTo("progress");
        assertThat(g.collection()).isEqualTo("test-instances");
        assertThat(g.x()).isEqualTo(new AnalysisGraphService.Axis("date", "Date"));
        assertThat(g.buckets()).extracting(b -> b.get("label")).containsExactly("2026-12-01", "2026-12-02", "2026-12-03");
        assertThat(g.buckets()).extracting(b -> b.get("size")).containsExactly(3L, 4L, 4L);
        // A line needs its zeros: every series has a point on every day.
        assertThat((List<?>) g.buckets().get(2).get("children")).hasSize(2);
    }

    @Test
    @DisplayName("a Trend graph goes the same way; \"Empty graph data\" (no rows) is an empty graph, not an error")
    void trendEmpty() {
        item("TrendGraph", "defect", timeDef("BG_STATUS", Map.of("DateRange.LastCount", "2",
                "DateRange.LastInterval", "Month")));
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("status", "BG_STATUS", "Status")));
        when(ota.configured()).thenReturn(true);
        when(ota.timeGraph(P, "trend", "defect", "BG_STATUS", TODAY.minusMonths(2), Map.of()))
                .thenReturn(new OtaSidecarClient.Outcome(200,
                        "{\"startDate\":null,\"columns\":[],\"rows\":[],\"total\":0}"));

        AnalysisGraphService.Graph g = service.draw(P, "7");

        assertThat(g.kind()).isEqualTo("trend");
        assertThat(g.buckets()).isEmpty();
    }

    @Test
    @DisplayName("a time graph whose rows are not one per day up to today is refused - resolution is not documented")
    void timeResolutionGuard() {
        item("ProgressGraph", "defect", timeDef("BG_STATUS", Map.of()));
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("status", "BG_STATUS", "Status")));
        when(ota.configured()).thenReturn(true);

        // Rows labelled 0, 1, 2 but starting a month ago: weekly or monthly points, not days.
        when(ota.timeGraph(any(), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(new OtaSidecarClient.Outcome(200, TIME_JSON.replace("2026-12-01", "2026-11-01")));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("time resolution");

        // Offsets that skip.
        when(ota.timeGraph(any(), anyString(), anyString(), anyString(), any(), any()))
                .thenReturn(new OtaSidecarClient.Outcome(200, TIME_JSON.replace("\"*1\"", "\"7\"")));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("time resolution");
    }

    @Test
    @DisplayName("a time graph is refused when it sums, shows changes, sets a resolution or period Alt-ALM does not read")
    void timeRefusals() {
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("status", "BG_STATUS", "Status")));
        when(ota.configured()).thenReturn(true);

        item("ProgressGraph", "defect", timeDef("BG_STATUS", Map.of("DisplayOptions", "Delta")));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("changes over time");
        item("ProgressGraph", "defect", timeDef("BG_STATUS", Map.of("TimeResolution", "Week")));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("time resolution");
        item("ProgressGraph", "defect", timeDef("BG_STATUS", Map.of("DateRange.PeriodType", "Custom")));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("period");
        item("ProgressGraph", "requirement", timeDef("RQ_REQ_STATUS", Map.of("ShowNotCoveredParents", "True")));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("not-covered parent");
        item("ProgressGraph", "component", timeDef("CO_STATUS", Map.of()));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("components");

        when(ota.configured()).thenReturn(false);
        item("TrendGraph", "defect", timeDef("BG_STATUS", Map.of()));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("OTA sidecar");
    }

    @Test
    @DisplayName("a missing item is not-found, not unsupported")
    void missing() {
        when(analysis.detail(P, "7")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(NoSuchElementException.class);
    }
}
