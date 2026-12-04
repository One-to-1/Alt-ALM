package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Test Lab reads that span more than one test set. READ-ONLY.
 *
 * <p>{@link #folderInstances}: every test instance in every test set under a test-set folder, sub-folders included
 * (user, 2026-12-04: "i want to be able to see all the test instances under a folder in that folder"). ALM has no
 * "instances under folder" query, so it is three batched {@code parent-id[a OR b]} / {@code cycle-id[...]} sweeps:
 * the folder's descendants, their test sets, those sets' instances.
 */
@Service
public class TestLabService {

    /** Ids per OR-query, as in {@link TreeService} (Q48: ~1 KB of query, well inside every probed length). */
    static final int IDS_PER_QUERY = 120;
    /** Folder-walk depth guard: a cycle or a malformed tree stops the walk instead of hanging the request. */
    static final int MAX_DEPTH = 32;
    /** At most this many instances are returned; more is reported as truncated, never silently cut. */
    static final int MAX_INSTANCES = 5_000;

    public record TestSet(String id, String name, String folderId) {
    }

    public record Instance(String id, String name, String status, String execDate, String testSetId, String testId) {
    }

    /**
     * @param folders   how many folders were searched: the folder itself plus every descendant
     * @param truncated true when there were more instances than {@link #MAX_INSTANCES} (or the walk hit its guard);
     *                  the list is then a prefix, and the UI must say so
     */
    public record FolderInstances(String folderId, int folders, List<TestSet> testSets, List<Instance> instances,
                                  boolean truncated) {
    }

    private final AlmEntityClient entities;

    public TestLabService(AlmEntityClient entities) {
        this.entities = entities;
    }

    public FolderInstances folderInstances(AlmProjectRef project, String folderId) {
        if (folderId == null || !folderId.trim().matches("-?\\d+")) {
            throw new IllegalArgumentException("folderId must be a numeric test-set-folder id");
        }
        String root = folderId.trim();
        boolean truncated = false;

        // 1. The folder and all its descendants, level by level.
        Set<String> folders = new LinkedHashSet<>(List.of(root));
        List<String> level = List.of(root);
        for (int depth = 0; !level.isEmpty(); depth++) {
            if (depth >= MAX_DEPTH) {
                truncated = true;
                break;
            }
            List<String> next = new ArrayList<>();
            for (AlmEntityPage.AlmEntity f : sweep(project, "test-set-folders", "parent-id", level, "id")) {
                String id = f.id().orElse("");
                if (!id.isBlank() && folders.add(id)) {
                    next.add(id);
                }
            }
            level = next;
        }

        // 2. Their test sets.
        List<TestSet> sets = new ArrayList<>();
        for (AlmEntityPage.AlmEntity s : sweep(project, "test-sets", "parent-id", List.copyOf(folders),
                "id", "name", "parent-id")) {
            sets.add(new TestSet(s.id().orElse(""), s.first("name").orElse(""), s.first("parent-id").orElse("")));
        }
        sets.sort(Comparator.comparing(TestSet::name, String.CASE_INSENSITIVE_ORDER));

        // 3. Those sets' instances, in set order, then by name.
        List<Instance> instances = new ArrayList<>();
        if (!sets.isEmpty()) {
            for (AlmEntityPage.AlmEntity i : sweep(project, "test-instances", "cycle-id",
                    sets.stream().map(TestSet::id).toList(), "id", "name", "status", "exec-date", "cycle-id",
                    "test-id")) {
                instances.add(new Instance(i.id().orElse(""), i.first("name").orElse(""), i.first("status").orElse(""),
                        i.first("exec-date").orElse(""), i.first("cycle-id").orElse(""), i.first("test-id").orElse("")));
            }
            Map<String, Integer> setOrder = new HashMap<>();
            for (int n = 0; n < sets.size(); n++) {
                setOrder.put(sets.get(n).id(), n);
            }
            instances.sort(Comparator.<Instance>comparingInt(i -> setOrder.getOrDefault(i.testSetId(), Integer.MAX_VALUE))
                    .thenComparing(Instance::name, String.CASE_INSENSITIVE_ORDER));
            if (instances.size() > MAX_INSTANCES) {
                instances = new ArrayList<>(instances.subList(0, MAX_INSTANCES));
                truncated = true;
            }
        }
        return new FolderInstances(root, folders.size(), sets, instances, truncated);
    }

    /** Every row of {@code collection} whose {@code field} is one of {@code ids}, chunked per {@link #IDS_PER_QUERY}. */
    private List<AlmEntityPage.AlmEntity> sweep(AlmProjectRef project, String collection, String field,
                                                List<String> ids, String... fields) {
        List<AlmEntityPage.AlmEntity> out = new ArrayList<>();
        for (int from = 0; from < ids.size(); from += IDS_PER_QUERY) {
            List<String> chunk = ids.subList(from, Math.min(from + IDS_PER_QUERY, ids.size()));
            // pageAll refuses (throws) beyond its ceiling rather than half-reading; one over the cap still reports
            // truncation through the caller's size check.
            out.addAll(entities.pageAll(project, collection,
                    AlmQuery.none().filterAnyOf(field, chunk).fields(fields), MAX_INSTANCES + 1));
        }
        return out;
    }
}
