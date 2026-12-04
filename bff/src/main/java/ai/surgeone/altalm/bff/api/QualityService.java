package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.stereotype.Service;

/**
 * My Homepage's data-quality checks (P7b #5): what a migration would trip over, found before it runs. READ-ONLY.
 *
 * <ul>
 *   <li><b>Orphans</b> - a reference to a record that does not exist. Driven by metadata, not a hand-kept list: every
 *       Reference field of the checked entities that names another checked entity ({@code test-instance.test-id} -> test,
 *       {@code run.testcycl-id} -> test-instance, {@code test.parent-id} -> test-folder, ...) is checked against that
 *       entity's ids. The three link collections have no Reference fields, so their probe-verified id fields are
 *       listed here (api-ref 6.2/6.3/6.5).</li>
 *   <li><b>Duplicate names</b> - the same name (case- and space-insensitive) under the same parent; defects by name.</li>
 *   <li><b>Empty required fields</b> - a field metadata marks required that a record leaves blank. REST writes bypass
 *       workflow, so such records exist; another system's import may refuse them.</li>
 * </ul>
 *
 * <p>Ids, names and field names only. Each collection is read once, capped at {@link #MAX_ROWS}; a bigger one is
 * reported as not checked rather than half-checked.
 */
@Service
public class QualityService {

    /** Entity -> collection, for every entity whose records are read (and so whose ids are known). */
    static final Map<String, String> CHECKED = orderedMap("requirement", "requirements", "test", "tests", "test-set",
            "test-sets", "test-instance", "test-instances", "run", "runs", "defect", "defects", "release", "releases",
            "release-cycle", "release-cycles", "test-folder", "test-folders", "test-set-folder", "test-set-folders");

    /** Link collections: field -> the entity its id points at. {@code null} target = decided per row by a type field. */
    private static final Map<String, Map<String, String>> LINKS = Map.of(
            "requirement-coverages", orderedMap("requirement-id", "requirement", "test-id", "test"),
            "req-traces", orderedMap("from-req-id", "requirement", "to-req-id", "requirement"),
            "defect-links", orderedMap("first-endpoint-id", "defect", "second-endpoint-id", null));

    static final int MAX_ROWS = 20_000;
    static final int SAMPLES = 20;

    public record Sample(String id, String name, String detail) {
    }

    /**
     * One finding. {@code kind}: {@code orphan}, {@code duplicate} or {@code empty-required}. {@code count} is every
     * affected record; {@code samples} at most {@link #SAMPLES} of them.
     */
    public record Finding(String kind, String collection, String field, String target, int count, List<Sample> samples) {
    }

    /** {@code errors}: collection -> why it was not checked (unreadable, too big). */
    public record Report(String project, String readAt, List<Finding> findings, Map<String, Integer> checkedRows,
                         Map<String, String> errors) {
    }

    private record Rows(List<AlmEntityPage.AlmEntity> rows, List<FieldDescriptor> fields) {
    }

    private final AlmEntityClient entities;
    private final AlmMetadataCatalog metadata;

    public QualityService(AlmEntityClient entities, AlmMetadataCatalog metadata) {
        this.entities = entities;
        this.metadata = metadata;
    }

    public Report check(AlmProjectRef project) {
        String readAt = OffsetDateTime.now(ZoneOffset.UTC).withNano(0).toString();
        Map<String, String> errors = new LinkedHashMap<>();
        Map<String, Rows> read = new LinkedHashMap<>();
        Map<String, Future<Rows>> pending = new LinkedHashMap<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Map.Entry<String, String> e : CHECKED.entrySet()) {
                pending.put(e.getValue(), pool.submit(() -> readEntity(project, e.getKey(), e.getValue())));
            }
            for (Map.Entry<String, Map<String, String>> l : LINKS.entrySet()) {
                pending.put(l.getKey(), pool.submit(() -> readLink(project, l.getKey(), l.getValue())));
            }
            for (Map.Entry<String, Future<Rows>> e : pending.entrySet()) {
                try {
                    read.put(e.getKey(), e.getValue().get());
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    if (cause instanceof AlmAccessPolicy.AccessDeniedException denied) {
                        throw denied;
                    }
                    errors.put(e.getKey(), cause.getMessage() == null ? cause.getClass().getSimpleName()
                            : cause.getMessage());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    errors.put(e.getKey(), "interrupted");
                }
            }
        }

        // Known ids per entity - only for entities actually read; a reference into an unread one is not judged.
        Map<String, Set<String>> ids = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : CHECKED.entrySet()) {
            Rows r = read.get(e.getValue());
            if (r != null) {
                Set<String> s = new HashSet<>();
                r.rows().forEach(row -> row.id().ifPresent(s::add));
                ids.put(e.getKey(), s);
            }
        }

        List<Finding> findings = new ArrayList<>();
        Map<String, Integer> checkedRows = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : CHECKED.entrySet()) {
            Rows r = read.get(e.getValue());
            if (r == null) {
                continue;
            }
            checkedRows.put(e.getValue(), r.rows().size());
            orphans(e.getValue(), r, ids, findings);
            duplicates(e.getKey(), e.getValue(), r, findings);
            emptyRequired(e.getValue(), r, findings);
        }
        for (Map.Entry<String, Map<String, String>> l : LINKS.entrySet()) {
            Rows r = read.get(l.getKey());
            if (r == null) {
                continue;
            }
            checkedRows.put(l.getKey(), r.rows().size());
            linkOrphans(l.getKey(), l.getValue(), r, ids, findings);
        }
        return new Report(project.domain() + "/" + project.project(), readAt, findings, checkedRows, errors);
    }

    private Rows readEntity(AlmProjectRef project, String entity, String collection) {
        List<FieldDescriptor> fields = metadata.fields(project, entity);
        Set<String> wanted = new LinkedHashSet<>(List.of("id"));
        for (FieldDescriptor f : fields) {
            if (f.name().equals("name") || f.name().equals("parent-id") || isCheckedReference(f) || isRequired(f)) {
                wanted.add(f.name());
            }
        }
        List<AlmEntityPage.AlmEntity> rows = entities.pageAll(project, collection,
                AlmQuery.none().fields(wanted.toArray(String[]::new)), MAX_ROWS);
        return new Rows(rows, fields);
    }

    private Rows readLink(AlmProjectRef project, String collection, Map<String, String> fields) {
        Set<String> wanted = new LinkedHashSet<>(List.of("id"));
        wanted.addAll(fields.keySet());
        if (collection.equals("defect-links")) {
            wanted.add("second-endpoint-type");
        }
        return new Rows(entities.pageAll(project, collection, AlmQuery.none().fields(wanted.toArray(String[]::new)),
                MAX_ROWS), List.of());
    }

    private static boolean isCheckedReference(FieldDescriptor f) {
        return f.referencedEntity() != null && CHECKED.containsKey(f.referencedEntity());
    }

    /** Required per metadata, minus what ALM fills itself (system, virtual) and the key. */
    private static boolean isRequired(FieldDescriptor f) {
        return f.required() && !f.system() && !f.virtual() && !f.name().equals("id");
    }

    private static void orphans(String collection, Rows r, Map<String, Set<String>> ids, List<Finding> out) {
        for (FieldDescriptor f : r.fields()) {
            if (!isCheckedReference(f) || !ids.containsKey(f.referencedEntity())) {
                continue;
            }
            Set<String> known = ids.get(f.referencedEntity());
            List<Sample> samples = new ArrayList<>();
            int count = 0;
            for (AlmEntityPage.AlmEntity row : r.rows()) {
                for (String v : row.all(f.name())) {
                    if (isReference(v, known) && !known.contains(v)) {
                        count++;
                        if (samples.size() < SAMPLES) {
                            samples.add(new Sample(row.id().orElse(null), row.first("name").orElse(null),
                                    f.name() + " = " + v));
                        }
                    }
                }
            }
            if (count > 0) {
                out.add(new Finding("orphan", collection, f.name(), f.referencedEntity(), count, samples));
            }
        }
    }

    private static void linkOrphans(String collection, Map<String, String> fields, Rows r,
                                    Map<String, Set<String>> ids, List<Finding> out) {
        for (Map.Entry<String, String> field : fields.entrySet()) {
            List<Sample> samples = new ArrayList<>();
            int count = 0;
            String reportedTarget = field.getValue();
            for (AlmEntityPage.AlmEntity row : r.rows()) {
                String target = field.getValue() != null ? field.getValue()
                        : row.first("second-endpoint-type").orElse("");
                Set<String> known = ids.get(target);
                if (known == null) {
                    continue; // a link into an entity this check does not read is not judged
                }
                String v = row.first(field.getKey()).orElse("");
                if (isReference(v, known) && !known.contains(v)) {
                    count++;
                    if (samples.size() < SAMPLES) {
                        samples.add(new Sample(row.id().orElse(null), null, field.getKey() + " = " + v + " (" + target
                                + ")"));
                    }
                }
            }
            if (count > 0) {
                out.add(new Finding("orphan", collection, field.getKey(),
                        reportedTarget == null ? "by second-endpoint-type" : reportedTarget, count, samples));
            }
        }
    }

    /**
     * Whether a value is a reference to judge. Blank is "no reference". {@code 0} and any NEGATIVE id are ALM
     * sentinels unless the target really has such a row - requirement 0 is the root ROW (probe 27), its parent
     * {@code -1} is not; the built-in test set 0 sits under {@code -2}, which no folder has (probe 69 continued).
     */
    private static boolean isReference(String v, Set<String> known) {
        if (v == null || v.isBlank()) {
            return false;
        }
        boolean sentinel = v.equals("0") || v.startsWith("-");
        return !(sentinel && !known.contains(v));
    }

    private static void duplicates(String entity, String collection, Rows r, List<Finding> out) {
        boolean hasName = r.fields().stream().anyMatch(f -> f.name().equals("name"));
        if (!hasName || entity.equals("run") || entity.equals("test-instance")) {
            return; // runs are named by ALM (Fast_Run_...), instances carry their test's name: repeats are normal
        }
        boolean hasParent = r.fields().stream().anyMatch(f -> f.name().equals("parent-id"));
        Map<String, List<AlmEntityPage.AlmEntity>> groups = new LinkedHashMap<>();
        for (AlmEntityPage.AlmEntity row : r.rows()) {
            String name = row.first("name").orElse("").trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
            if (name.isEmpty()) {
                continue;
            }
            String key = (hasParent ? row.first("parent-id").orElse("") : "") + "\u0000" + name;
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
        }
        List<Sample> samples = new ArrayList<>();
        int count = 0;
        for (List<AlmEntityPage.AlmEntity> g : groups.values()) {
            if (g.size() < 2) {
                continue;
            }
            count += g.size();
            for (AlmEntityPage.AlmEntity row : g) {
                if (samples.size() < SAMPLES) {
                    samples.add(new Sample(row.id().orElse(null), row.first("name").orElse(null),
                            hasParent ? "parent " + row.first("parent-id").orElse("?") + ", " + g.size() + " alike"
                                    : g.size() + " alike"));
                }
            }
        }
        if (count > 0) {
            out.add(new Finding("duplicate", collection, "name", hasParent ? "same parent" : null, count, samples));
        }
    }

    private static void emptyRequired(String collection, Rows r, List<Finding> out) {
        for (FieldDescriptor f : r.fields()) {
            if (!isRequired(f)) {
                continue;
            }
            List<Sample> samples = new ArrayList<>();
            int count = 0;
            for (AlmEntityPage.AlmEntity row : r.rows()) {
                if (row.all(f.name()).stream().allMatch(v -> v == null || v.isBlank())) {
                    count++;
                    if (samples.size() < SAMPLES) {
                        samples.add(new Sample(row.id().orElse(null), row.first("name").orElse(null), f.label()));
                    }
                }
            }
            if (count > 0) {
                out.add(new Finding("empty-required", collection, f.name(), f.label(), count, samples));
            }
        }
    }

    private static <V> Map<String, V> orderedMap(Object... kv) {
        Map<String, V> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            @SuppressWarnings("unchecked")
            V v = (V) kv[i + 1];
            m.put((String) kv[i], v);
        }
        return java.util.Collections.unmodifiableMap(m);
    }
}
