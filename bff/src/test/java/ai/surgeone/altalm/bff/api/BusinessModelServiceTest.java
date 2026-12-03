package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.ota.OtaSidecarClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Business Models (probe 67): REST folders, sidecar models, and an element's geometry read as ALM stored it. */
class BusinessModelServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final OtaSidecarClient ota = mock(OtaSidecarClient.class);
    private final BusinessModelService service =
            new BusinessModelService(entities, ota, new AlmAccessPolicy(P, Set.of()));

    /** Shaped as the sidecar answered on an enrolled project (probe 67) - invented names and numbers. */
    private static final String MODEL = """
            {"model":{"BPMM_ID":"3","BPMM_NAME":"Order to cash","BPMM_PARENT_ID":"2","BPMM_NOTATION":"BPMN",
                      "BPMM_ACTIVITIES_COUNT":"4","BPMM_PATHS_COUNT":"1","BPMM_IS_SUB_MODEL":"N"},
             "elements":[
               {"BPME_ID":"10","BPME_GUID":"g-a","BPME_NAME":"Take order","BPME_ELEMENT_TYPE_ID":"bpmn_activity_task",
                "BPME_LOCATION_X":"120","BPME_LOCATION_Y":"40.5","BPME_WIDTH":"90","BPME_HEIGHT":"60"},
               {"BPME_ID":"11","BPME_GUID":"g-f","BPME_ELEMENT_TYPE_ID":"bpmn_connector_sequenceflow",
                "BPME_POINTS":"210,70_260,70_260,120","BPME_SOURCE_GUID":"g-a","BPME_TARGET_GUID":"g-b"},
               {"BPME_ID":"12","BPME_GUID":"g-x","BPME_ELEMENT_TYPE_ID":"epc_connector_arrow",
                "BPME_POINTS":"oops","BPME_LOCATION_X":""}
             ],
             "paths":[{"BPMP_ID":"5","BPMP_NAME":"Happy path","BPMP_ACTIVITIES_COUNT":"3"}]}""";

    @Test
    @DisplayName("a model's elements keep ALM's geometry; points parse from x,y_x,y; anything unreadable is absent")
    void detail() {
        when(ota.configured()).thenReturn(true);
        when(ota.bpmModel(P, "3")).thenReturn(new OtaSidecarClient.Outcome(200, MODEL));

        BusinessModelService.Detail d = service.model(P, "3");

        assertThat(d.model().name()).isEqualTo("Order to cash");
        assertThat(d.model().notation()).isEqualTo("BPMN");
        assertThat(d.model().activities()).isEqualTo(4);
        assertThat(d.model().subModel()).isFalse();
        BusinessModelService.Element task = d.elements().get(0);
        assertThat(List.of(task.x(), task.y(), task.width(), task.height())).containsExactly(120.0, 40.5, 90.0, 60.0);
        assertThat(task.points()).isEmpty();
        BusinessModelService.Element flow = d.elements().get(1);
        assertThat(flow.points()).hasSize(3);
        assertThat(flow.points().get(2)).containsExactly(260.0, 120.0);
        assertThat(List.of(flow.source(), flow.target())).containsExactly("g-a", "g-b");
        assertThat(flow.name()).isNull();
        BusinessModelService.Element broken = d.elements().get(2);
        assertThat(broken.points()).isEmpty();
        assertThat(broken.x()).isNull();
        assertThat(d.paths()).singleElement().satisfies(p -> {
            assertThat(p.name()).isEqualTo("Happy path");
            assertThat(p.activities()).isEqualTo(3);
        });
    }

    @Test
    @DisplayName("the tree is REST's folders and the sidecar's models")
    void tree() {
        Map<String, List<String>> f = new LinkedHashMap<>();
        f.put("id", List.of("2"));
        f.put("name", List.of("Models"));
        f.put("parent-id", List.of("0"));
        when(entities.pageAll(eq(P), eq("bpm-folders"), any(AlmQuery.class), anyInt()))
                .thenReturn(List.of(new AlmEntityPage.AlmEntity("bpm-folder", f, 0, "Success", "")));
        when(ota.configured()).thenReturn(true);
        when(ota.bpmModels(P)).thenReturn(new OtaSidecarClient.Outcome(200,
                "{\"models\":[{\"BPMM_ID\":\"3\",\"BPMM_NAME\":\"Order to cash\",\"BPMM_PARENT_ID\":\"2\"}]}"));

        BusinessModelService.Tree t = service.tree(P);

        assertThat(t.folders()).containsExactly(new BusinessModelService.Folder("2", "Models", "0"));
        assertThat(t.models()).singleElement().satisfies(m -> assertThat(m.parentId()).isEqualTo("2"));
    }

    @Test
    @DisplayName("no sidecar, or one not answering, is Unavailable with the reason; a sidecar failure is not that")
    void unavailable() {
        when(entities.pageAll(any(), any(), any(), anyInt())).thenReturn(List.of());
        assertThatThrownBy(() -> service.tree(P)).isInstanceOf(BusinessModelService.Unavailable.class)
                .hasMessageContaining("does not run the OTA sidecar");
        when(ota.configured()).thenReturn(true);
        when(ota.bpmModel(P, "3")).thenReturn(new OtaSidecarClient.Outcome(0, ""));
        assertThatThrownBy(() -> service.model(P, "3")).isInstanceOf(BusinessModelService.Unavailable.class)
                .hasMessageContaining("not answering");
        when(ota.bpmModel(P, "3")).thenReturn(new OtaSidecarClient.Outcome(502, "{}"));
        assertThatThrownBy(() -> service.model(P, "3")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("a project nobody enrolled is refused before the sidecar is asked; a bad id before anything")
    void refusals() {
        AlmProjectRef other = new AlmProjectRef("DOM", "OTHER");
        when(ota.configured()).thenReturn(true);
        assertThatThrownBy(() -> service.model(other, "3")).isInstanceOf(AlmAccessPolicy.AccessDeniedException.class);
        assertThatThrownBy(() -> service.model(P, "3/../x")).isInstanceOf(IllegalArgumentException.class);
        verify(ota, never()).bpmModel(any(), any());
    }
}
