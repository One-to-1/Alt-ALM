package ai.surgeone.altalm.bff.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Duplicate a record (ALM's Copy/Paste, user 2026-12-04) - invented fields and rows. */
class DuplicateServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("D", "P");

    private final RecordService records = mock(RecordService.class);
    private final AlmEntityClient reads = mock(AlmEntityClient.class);
    private final AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
    private final DuplicateService service = new DuplicateService(records, reads, metadata);

    private static FieldDescriptor f(String name, boolean editable, boolean required, boolean virtual) {
        return new FieldDescriptor(name, "X_" + name, AlmFieldType.STRING, name, required, editable, true, virtual,
                false, true, true, true, 0, 255);
    }

    private static AlmEntityPage.AlmEntity row(String... kv) {
        Map<String, List<String>> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1] == null ? List.of() : List.of(kv[i + 1]));
        }
        return new AlmEntityPage.AlmEntity("x", m, 0, "Success", "");
    }

    private static WriteDto.WriteResponse committed(String id) {
        return new WriteDto.WriteResponse("COMMITTED", id, false, false, null, null, List.of());
    }

    @Test
    @DisplayName("copies editable content; never ALM's computed fields, history, the comment thread or virtual fields")
    void copyRule() {
        List<FieldDescriptor> fields = List.of(f("name", true, true, false), f("description", true, false, false),
                f("parent-id", false, false, false), f("last-modified", false, false, false),
                f("creation-time", true, false, false), f("exec-status", true, false, false),
                f("dev-comments", true, false, false), f("vc-cur-ver", false, false, false),
                f("steps", false, false, false), f("computed", true, false, true), f("severity", true, true, false),
                f("owner", true, false, false));
        AlmEntityPage.AlmEntity src = row("name", "A", "description", "<html>d</html>", "parent-id", "4",
                "last-modified", "x", "creation-time", "2026-01-01", "exec-status", "Passed", "dev-comments", "c",
                "vc-cur-ver", "1", "steps", "3", "computed", "y", "severity", "2", "owner", null);

        Map<String, List<String>> out = DuplicateService.copyable(fields, src, "dev-comments");

        assertThat(out.keySet()).containsExactly("name", "description", "parent-id", "severity");
    }

    @Test
    @DisplayName("a history field a project made REQUIRED keeps the original's value: ALM refuses the create without it")
    void requiredHistoryIsKept() {
        Map<String, List<String>> out = DuplicateService.copyable(List.of(f("creation-time", true, true, false)),
                row("creation-time", "2026-01-01"), null);
        assertThat(out).containsEntry("creation-time", List.of("2026-01-01"));
    }

    @Test
    @DisplayName("a test copy is named '(copy)' or the next free '(copy N)', and its parameters go in before its steps")
    void testCopyNameAndChildren() {
        when(metadata.fields(eq(P), any())).thenReturn(List.of(f("name", true, true, false),
                f("parent-id", true, true, false), f("description", true, false, false)));
        when(records.commentField(P, "tests")).thenReturn(Optional.of("dev-comments"));
        when(reads.page(eq(P), eq("tests"), any(AlmQuery.class)))
                .thenReturn(new AlmEntityPage(List.of(row("id", "5", "name", "Login", "parent-id", "2")), 1));
        when(reads.pageAll(eq(P), eq("tests"), any(AlmQuery.class), anyInt()))
                .thenReturn(List.of(row("id", "5", "name", "Login"), row("id", "6", "name", "login (copy)")));
        when(reads.pageAll(eq(P), eq("test-parameters"), any(AlmQuery.class), anyInt()))
                .thenReturn(List.of(row("id", "9", "name", "user", "default-value", "<html>bob</html>")));
        when(reads.pageAll(eq(P), eq("design-steps"), any(AlmQuery.class), anyInt())).thenReturn(List.of(
                row("id", "21", "name", "Step 2", "step-order", "2"), row("id", "20", "name", "Step 1", "step-order", "1")));
        List<String> order = new ArrayList<>();
        when(records.create(eq(P), any(), anyMap())).thenAnswer(inv -> {
            String c = inv.getArgument(1);
            Map<String, List<String>> fields = inv.getArgument(2);
            order.add(c + ":" + fields.get("name").getFirst() + ":" + fields.getOrDefault("parent-id", List.of("")).getFirst());
            return committed(c.equals("tests") ? "77" : "1");
        });

        DuplicateService.Result r = service.duplicate(P, "tests", "5");

        assertThat(r.name()).isEqualTo("Login (copy 2)");
        assertThat(order).containsExactly("tests:Login (copy 2):2", "test-parameters:user:77",
                "design-steps:Step 1:77", "design-steps:Step 2:77");
        assertThat(r.parametersCopied()).isEqualTo(1);
        assertThat(r.stepsCopied()).isEqualTo(2);
    }

    @Test
    @DisplayName("when the copy itself was not created, no children are written under a missing id")
    void noChildrenWithoutTheCopy() {
        when(metadata.fields(eq(P), any())).thenReturn(List.of(f("name", true, true, false)));
        when(records.commentField(P, "tests")).thenReturn(Optional.empty());
        when(reads.page(eq(P), eq("tests"), any(AlmQuery.class)))
                .thenReturn(new AlmEntityPage(List.of(row("id", "5", "name", "Login")), 1));
        when(records.create(eq(P), eq("tests"), anyMap()))
                .thenReturn(new WriteDto.WriteResponse("UNKNOWN", null, false, false, null, null, List.of()));

        DuplicateService.Result r = service.duplicate(P, "tests", "5");

        assertThat(r.record().outcome()).isEqualTo("UNKNOWN");
        verify(records, never()).create(eq(P), eq("design-steps"), anyMap());
    }

    @Test
    @DisplayName("only the four record kinds, and only numeric ids")
    void refusals() {
        assertThatThrownBy(() -> service.duplicate(P, "runs", "1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.duplicate(P, "tests", "1 OR 2")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a defect copy is just '(copy)': defects have no folder and ALM allows repeated names")
    void defectName() {
        when(metadata.fields(eq(P), any())).thenReturn(List.of(f("name", true, true, false)));
        when(records.commentField(P, "defects")).thenReturn(Optional.empty());
        when(reads.page(eq(P), eq("defects"), any(AlmQuery.class)))
                .thenReturn(new AlmEntityPage(List.of(row("id", "3", "name", "Crash")), 1));
        ArgumentCaptor<Map<String, List<String>>> body = ArgumentCaptor.captor();
        when(records.create(eq(P), eq("defects"), body.capture())).thenReturn(committed("30"));

        assertThat(service.duplicate(P, "defects", "3").name()).isEqualTo("Crash (copy)");
        verify(reads, never()).pageAll(any(), eq("defects"), any(), anyInt());
    }
}
