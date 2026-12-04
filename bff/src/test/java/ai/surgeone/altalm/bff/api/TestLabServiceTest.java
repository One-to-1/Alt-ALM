package ai.surgeone.altalm.bff.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** All test instances under a test-set folder (user, 2026-12-04). Invented folders, sets and instances. */
class TestLabServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("D", "P");

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final TestLabService service = new TestLabService(entities);

    private static AlmEntityPage.AlmEntity row(String... kv) {
        Map<String, List<String>> f = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            f.put(kv[i], List.of(kv[i + 1]));
        }
        return new AlmEntityPage.AlmEntity("x", f, 0, "Success", "");
    }

    /** Answers a collection from rows keyed by the value of the filtered field. */
    private void stub(String collection, String field, Map<String, List<AlmEntityPage.AlmEntity>> byParent) {
        when(entities.pageAll(eq(P), eq(collection), any(AlmQuery.class), anyInt())).thenAnswer(inv -> {
            String q = ((AlmQuery) inv.getArgument(2)).toQueryString();
            String clause = q.substring(q.indexOf(field + "[") + field.length() + 1, q.indexOf(']', q.indexOf(field + "[")));
            List<AlmEntityPage.AlmEntity> out = new ArrayList<>();
            for (String id : clause.split("%20OR%20")) {
                out.addAll(byParent.getOrDefault(id, List.of()));
            }
            return out;
        });
    }

    @Test
    @DisplayName("walks sub-folders, collects their test sets, and lists every instance grouped by set")
    void collectsAcrossSubFolders() {
        // 10 -> 11 -> 12; sets: B in 10, A in 12; nothing in 11.
        stub("test-set-folders", "parent-id", Map.of("10", List.of(row("id", "11")), "11", List.of(row("id", "12"))));
        stub("test-sets", "parent-id", Map.of(
                "10", List.of(row("id", "501", "name", "B set", "parent-id", "10")),
                "12", List.of(row("id", "502", "name", "A set", "parent-id", "12"))));
        stub("test-instances", "cycle-id", Map.of(
                "501", List.of(row("id", "1", "name", "zeta", "status", "Passed", "cycle-id", "501", "test-id", "7")),
                "502", List.of(row("id", "2", "name", "beta", "status", "Failed", "cycle-id", "502", "test-id", "8"),
                        row("id", "3", "name", "alpha", "status", "No Run", "cycle-id", "502", "test-id", "9"))));

        TestLabService.FolderInstances r = service.folderInstances(P, "10");

        assertThat(r.folders()).isEqualTo(3);
        assertThat(r.testSets()).extracting(TestLabService.TestSet::name).containsExactly("A set", "B set");
        // Set order (A before B), then name within a set.
        assertThat(r.instances()).extracting(TestLabService.Instance::id).containsExactly("3", "2", "1");
        assertThat(r.instances().get(0).testSetId()).isEqualTo("502");
        assertThat(r.truncated()).isFalse();
    }

    @Test
    @DisplayName("a folder with no test sets is an empty answer, with no instance query at all")
    void emptyFolder() {
        stub("test-set-folders", "parent-id", Map.of());
        stub("test-sets", "parent-id", Map.of());

        TestLabService.FolderInstances r = service.folderInstances(P, "10");

        assertThat(r.instances()).isEmpty();
        org.mockito.Mockito.verify(entities, org.mockito.Mockito.never())
                .pageAll(eq(P), eq("test-instances"), any(AlmQuery.class), anyInt());
    }

    @Test
    @DisplayName("a folder cycle stops the walk instead of looping")
    void cycleIsBounded() {
        stub("test-set-folders", "parent-id", Map.of("10", List.of(row("id", "11")), "11", List.of(row("id", "10"))));
        stub("test-sets", "parent-id", Map.of());

        assertThat(service.folderInstances(P, "10").folders()).isEqualTo(2);
    }

    @Test
    @DisplayName("the folder id reaches an ALM query, so only a number is accepted")
    void rejectsNonNumericId() {
        assertThatThrownBy(() -> service.folderInstances(P, "1]OR[x")).isInstanceOf(IllegalArgumentException.class);
    }
}
