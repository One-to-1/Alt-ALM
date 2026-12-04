package ai.surgeone.altalm.bff.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Data-quality checks (P7b #5) over invented rows: orphans, duplicate names, empty required fields. */
class QualityServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
    private final QualityService service = new QualityService(entities, metadata);

    /** collection -> rows; anything not put here reads as an empty collection. */
    private final Map<String, List<AlmEntityPage.AlmEntity>> rows = new HashMap<>();

    @BeforeEach
    void stub() {
        when(metadata.fields(eq(P), anyString())).thenReturn(List.of(plain("id"), plain("name")));
        when(entities.pageAll(eq(P), anyString(), any(AlmQuery.class), anyInt()))
                .thenAnswer(inv -> rows.getOrDefault((String) inv.getArgument(1), List.of()));
    }

    private static FieldDescriptor plain(String name) {
        return new FieldDescriptor(name, "X_" + name, AlmFieldType.STRING, "Label " + name, false, true, false, false,
                false, true, true, true, 0, 255);
    }

    private static FieldDescriptor ref(String name, String target) {
        return new FieldDescriptor(name, "X_" + name, AlmFieldType.REFERENCE, "Label " + name, false, true, false,
                false, false, true, true, true, 0, 0, target);
    }

    private static FieldDescriptor required(String name, boolean system) {
        return new FieldDescriptor(name, "X_" + name, AlmFieldType.STRING, "Label " + name, true, true, system, false,
                false, true, true, true, 0, 255);
    }

    private static AlmEntityPage.AlmEntity row(String... kv) {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            fields.put(kv[i], kv[i + 1] == null ? List.of() : List.of(kv[i + 1]));
        }
        return new AlmEntityPage.AlmEntity("x", fields, 0, "Success", "");
    }

    private static List<QualityService.Finding> of(QualityService.Report r, String kind, String collection) {
        List<QualityService.Finding> out = new ArrayList<>();
        r.findings().stream().filter(f -> f.kind().equals(kind) && f.collection().equals(collection)).forEach(out::add);
        return out;
    }

    @Test
    @DisplayName("a Reference field naming a checked entity is checked against that entity's ids; root sentinels are not orphans")
    void orphansFromMetadata() {
        when(metadata.fields(P, "test-instance")).thenReturn(List.of(plain("id"), ref("test-id", "test")));
        rows.put("tests", List.of(row("id", "1"), row("id", "2")));
        rows.put("test-instances", List.of(row("id", "10", "test-id", "1"), row("id", "11", "test-id", "99"),
                row("id", "12", "test-id", "-1"), row("id", "13", "test-id", null),
                row("id", "14", "test-id", "-2")));

        QualityService.Report report = service.check(P);

        assertThat(of(report, "orphan", "test-instances")).singleElement().satisfies(f -> {
            assertThat(f.field()).isEqualTo("test-id");
            assertThat(f.target()).isEqualTo("test");
            assertThat(f.count()).isEqualTo(1);
            assertThat(f.samples()).extracting(QualityService.Sample::id).containsExactly("11");
        });
        assertThat(report.checkedRows()).containsEntry("test-instances", 5).containsEntry("tests", 2);
        assertThat(report.errors()).isEmpty();
    }

    @Test
    @DisplayName("⚠️ 0 is a sentinel only when no such row exists: requirement 0 is the root ROW (probe 27)")
    void zeroIsARealIdWhenItExists() {
        when(metadata.fields(P, "requirement")).thenReturn(List.of(plain("id"), plain("name"),
                ref("parent-id", "requirement")));
        rows.put("requirements", List.of(row("id", "0", "name", "Root", "parent-id", "-1"),
                row("id", "5", "name", "A", "parent-id", "0")));

        assertThat(of(service.check(P), "orphan", "requirements")).isEmpty();
    }

    @Test
    @DisplayName("link rows are checked per endpoint; a defect link's second end is judged by its type")
    void linkOrphans() {
        rows.put("defects", List.of(row("id", "1")));
        rows.put("tests", List.of(row("id", "7")));
        rows.put("defect-links", List.of(
                row("id", "100", "first-endpoint-id", "1", "second-endpoint-id", "7", "second-endpoint-type", "test"),
                row("id", "101", "first-endpoint-id", "1", "second-endpoint-id", "8", "second-endpoint-type", "test"),
                row("id", "102", "first-endpoint-id", "2", "second-endpoint-id", "3", "second-endpoint-type", "run-step")));

        List<QualityService.Finding> found = of(service.check(P), "orphan", "defect-links");

        assertThat(found).extracting(QualityService.Finding::field)
                .containsExactly("first-endpoint-id", "second-endpoint-id");
        assertThat(found.get(0).samples()).extracting(QualityService.Sample::id).containsExactly("102");
        // 102's second end is a run-step, which this check does not read: not judged.
        assertThat(found.get(1).samples()).extracting(QualityService.Sample::id).containsExactly("101");
        assertThat(found.get(1).target()).isEqualTo("by second-endpoint-type");
    }

    @Test
    @DisplayName("duplicates: same name under the same parent, case- and space-insensitive; runs are never checked")
    void duplicates() {
        when(metadata.fields(P, "test")).thenReturn(List.of(plain("id"), plain("name"), ref("parent-id", "test-folder")));
        rows.put("test-folders", List.of(row("id", "2"), row("id", "3")));
        rows.put("tests", List.of(row("id", "1", "name", "Login", "parent-id", "2"),
                row("id", "2", "name", " login ", "parent-id", "2"),
                row("id", "3", "name", "Login", "parent-id", "3")));
        rows.put("runs", List.of(row("id", "1", "name", "Fast_Run"), row("id", "2", "name", "Fast_Run")));

        QualityService.Report report = service.check(P);

        assertThat(of(report, "duplicate", "tests")).singleElement().satisfies(f -> {
            assertThat(f.count()).isEqualTo(2);
            assertThat(f.samples()).extracting(QualityService.Sample::id).containsExactly("1", "2");
        });
        assertThat(of(report, "duplicate", "runs")).isEmpty();
    }

    @Test
    @DisplayName("empty required: metadata-required, non-system fields left blank are counted; system ones are ALM's")
    void emptyRequired() {
        when(metadata.fields(P, "defect")).thenReturn(List.of(plain("id"), plain("name"), required("severity", false),
                required("creation-time", true)));
        rows.put("defects", List.of(row("id", "1", "name", "a", "severity", "2-High"),
                row("id", "2", "name", "b", "severity", null), row("id", "3", "name", "c", "severity", " ")));

        assertThat(of(service.check(P), "empty-required", "defects")).singleElement().satisfies(f -> {
            assertThat(f.field()).isEqualTo("severity");
            assertThat(f.target()).isEqualTo("Label severity");
            assertThat(f.count()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("an unreadable collection is reported and its references are not judged, rather than all orphans")
    void unreadIsNotJudged() {
        when(metadata.fields(P, "test-instance")).thenReturn(List.of(plain("id"), ref("test-id", "test")));
        when(entities.pageAll(eq(P), eq("tests"), any(AlmQuery.class), anyInt()))
                .thenThrow(new IllegalStateException("tests reports 25000 matching rows, more than the 20000"));
        rows.put("test-instances", List.of(row("id", "10", "test-id", "1")));

        QualityService.Report report = service.check(P);

        assertThat(report.errors()).containsKey("tests");
        assertThat(report.checkedRows()).doesNotContainKey("tests");
        assertThat(of(report, "orphan", "test-instances")).isEmpty();
    }

    @Test
    @DisplayName("a project that is not enrolled is refused as a whole (403), not reported as gaps")
    void refusedProject() {
        when(entities.pageAll(eq(P), anyString(), any(AlmQuery.class), anyInt()))
                .thenThrow(new AlmAccessPolicy.AccessDeniedException("not enrolled"));

        assertThatThrownBy(() -> service.check(P)).isInstanceOf(AlmAccessPolicy.AccessDeniedException.class);
    }
}
