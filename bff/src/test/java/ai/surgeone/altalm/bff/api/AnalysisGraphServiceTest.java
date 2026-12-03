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
        when(grids.groups(P, "defects", "owner,status")).thenReturn(buckets);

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
        when(grids.groups(P, "requirements", "status")).thenReturn(List.of());
        assertThat(service.draw(P, "7").groupBy()).isNull();
    }

    @Test
    @DisplayName("refused, never approximated: filter, sum, other kinds, unread modules, unknown columns, not groupable")
    void refusals() {
        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, true));
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(AnalysisGraphService.Unsupported.class)
                .hasMessageContaining("filter");

        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, "BG_ACTUAL_FIX_TIME", false));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("counts only");

        item("ProgressGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, false));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("this one is a progress graph");
        assertThat(AnalysisGraphService.kindOf("AgeGraph")).isEqualTo("an age graph");

        item("SummaryGraph", "component", new AnalysisService.GraphDefinition("CO_STATUS", null, null, false));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("components");

        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_USER_99", null, null, false));
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("status", "BG_STATUS", "Status")));
        assertThatThrownBy(() -> service.draw(P, "7")).hasMessageContaining("BG_USER_99").hasMessageContaining("related");
        verify(grids, never()).groups(any(), anyString(), anyString());

        item("SummaryGraph", "defect", new AnalysisService.GraphDefinition("BG_STATUS", null, null, false));
        when(grids.groups(P, "defects", "status")).thenThrow(new IllegalArgumentException("not groupable"));
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(AnalysisGraphService.Unsupported.class)
                .hasMessageContaining("not groupable");
    }

    @Test
    @DisplayName("a missing item is not-found, not unsupported")
    void missing() {
        when(analysis.detail(P, "7")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.draw(P, "7")).isInstanceOf(NoSuchElementException.class);
    }
}
