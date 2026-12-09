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

/** Libraries (P7d, probe 71): the sidecar's libraries, parts named over REST, capture states decoded. */
class LibraryServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final OtaSidecarClient ota = mock(OtaSidecarClient.class);
    private final LibraryService service = new LibraryService(entities, ota, new AlmAccessPolicy(P, Set.of()));

    /** Shaped as the sidecar answered on the sandbox (probe 71) - invented names, users and dates. */
    private static final String BODY = """
            {"folders":[{"LIBFOL_ID":"1","LIBFOL_NAME":"Libraries","LIBFOL_PARENT_ID":"-1"}],
             "libraries":[
               {"LIB_ID":"1001","LIB_NAME":"Broken","LIB_PARENT_ID":"1","LIB_CREATED_BY":"user-a",
                "LIB_CREATION_DATE":"2026-12-08 00:00:00",
                "parts":[{"LIBPRT_ID":"1001","LIBPRT_NAME":"p1","LIBPRT_LIB_ID":"1001",
                          "LIBPRT_ROOT_ENTITY":"TestFolder","LIBPRT_ROOT_KEY":"1045"}],
                "baselines":[{"BL_ID":"1001","BL_NAME":"b1","BL_CAPTURE_STATE":"3","BL_IS_REPOSITORY_CAPTURED":"Y"},
                             {"BL_ID":"1002","BL_NAME":"b2","BL_CAPTURE_STATE":"2","BL_IS_REPOSITORY_CAPTURED":null}]},
               {"LIB_ID":"1002","LIB_NAME":"Good","LIB_PARENT_ID":"1",
                "LIB_DESCRIPTION":"<html><body><p>Release&nbsp;1 &amp; 2</p><script>x()</script></body></html>",
                "parts":[{"LIBPRT_ID":"1002","LIBPRT_NAME":"p2","LIBPRT_LIB_ID":"1002",
                          "LIBPRT_ROOT_ENTITY":"ALL_LISTS","LIBPRT_ROOT_KEY":"1045"},
                         {"LIBPRT_ID":"1003","LIBPRT_NAME":"p3","LIBPRT_LIB_ID":"1002",
                          "LIBPRT_ROOT_ENTITY":"COMPONENT_FOLDER","LIBPRT_ROOT_KEY":"7"}],
                "baselines":[{"BL_ID":"1003","BL_NAME":"b3","BL_CAPTURE_STATE":"9"}]}
             ]}""";

    private static AlmEntityPage.AlmEntity entity(String id, String name) {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("id", List.of(id));
        fields.put("name", List.of(name));
        return new AlmEntityPage.AlmEntity("test-folder", fields, 0, "Success", "");
    }

    @Test
    @DisplayName("parts named over REST where ALM's table is readable; TestFolder flagged, never guessed; states decoded")
    void view() {
        when(ota.configured()).thenReturn(true);
        when(ota.libraries(P)).thenReturn(new OtaSidecarClient.Outcome(200, BODY));
        when(entities.pageAll(eq(P), eq("test-folders"), any(AlmQuery.class), anyInt()))
                .thenReturn(List.of(entity("1045", "Regression")));

        LibraryService.View v = service.view(P);

        assertThat(v.folders()).containsExactly(new LibraryService.Folder("1", "Libraries", "-1"));
        LibraryService.Library broken = v.libraries().get(0);
        assertThat(broken.parts()).singleElement().satisfies(p -> {
            assertThat(p.recognised()).isFalse();
            assertThat(p.table()).isEqualTo("TestFolder");
            assertThat(p.collection()).isNull();
            assertThat(p.rootName()).isNull();
        });
        assertThat(broken.baselines()).extracting(LibraryService.Baseline::state).containsExactly("CAPTURED", "FAILED");
        assertThat(broken.baselines()).extracting(LibraryService.Baseline::repositoryCaptured).containsExactly(true, false);

        LibraryService.Library good = v.libraries().get(1);
        assertThat(good.description()).isEqualTo("Release 1 & 2");
        assertThat(good.parts().get(0)).isEqualTo(new LibraryService.Part("1002", "p2", "ALL_LISTS", "1045",
                "Test Plan folder", "test-folders", "Regression", true));
        // Business Components: REST answers 403, so the part is known but not looked up.
        assertThat(good.parts().get(1).recognised()).isTrue();
        assertThat(good.parts().get(1).collection()).isNull();
        assertThat(good.baselines().get(0).state()).isNull();
        verify(entities, never()).pageAll(eq(P), eq("requirements"), any(AlmQuery.class), anyInt());
    }

    @Test
    @DisplayName("a failed name lookup costs only the names; no sidecar or a silent one is Unavailable")
    void degradedPaths() {
        when(ota.configured()).thenReturn(true);
        when(ota.libraries(P)).thenReturn(new OtaSidecarClient.Outcome(200, BODY));
        when(entities.pageAll(eq(P), eq("test-folders"), any(AlmQuery.class), anyInt()))
                .thenThrow(new IllegalStateException("upstream"));
        assertThat(service.view(P).libraries().get(1).parts().get(0).rootName()).isNull();

        when(ota.libraries(P)).thenReturn(new OtaSidecarClient.Outcome(0, ""));
        assertThatThrownBy(() -> service.view(P)).isInstanceOf(LibraryService.Unavailable.class);
        when(ota.libraries(P)).thenReturn(new OtaSidecarClient.Outcome(502, "{}"));
        assertThatThrownBy(() -> service.view(P)).isInstanceOf(IllegalStateException.class);
        when(ota.configured()).thenReturn(false);
        assertThatThrownBy(() -> service.view(P)).isInstanceOf(LibraryService.Unavailable.class);
    }

    @Test
    @DisplayName("an unenrolled project is refused before the sidecar is asked")
    void refused() {
        AlmProjectRef other = new AlmProjectRef("DOM", "OTHER");
        when(ota.configured()).thenReturn(true);
        assertThatThrownBy(() -> service.view(other)).isInstanceOf(AlmAccessPolicy.AccessDeniedException.class);
        verify(ota, never()).libraries(other);
    }

    @Test
    @DisplayName("a memo description becomes text; capture states outside 0-3 are unknown")
    void helpers() {
        assertThat(LibraryService.plain("<p>a&lt;b</p>\n<p>c</p>")).isEqualTo("a<b c");
        assertThat(LibraryService.plain("<html><body></body></html>")).isNull();
        assertThat(LibraryService.state("0")).isEqualTo("NOT_CAPTURED");
        assertThat(LibraryService.state("1")).isEqualTo("CAPTURING");
        assertThat(LibraryService.state("x")).isNull();
    }
}
