package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Duplicate a record - ALM's Copy/Paste (user, 2026-12-04). The copy lands beside the original (same parent) as
 * "{name} (copy)", the first such name free among its siblings; a TEST also gets its parameters and design steps,
 * parameters first because steps refer to them by {@code <<<name>>>}.
 *
 * <p>What is copied is decided per field from metadata, because what ALM computes must not be copied:
 * <ul>
 *   <li>{@code editable=false} fields are ALM's own (last-modified, steps, step-param, recycled, attachment,
 *       has-rich-content, no-of-sons, vc-*): never copied - checked live on the sandbox, 2026-12-04;</li>
 *   <li>{@link #NOT_COPIED}: editable, but describing the ORIGINAL's history or place - when it was made, how its
 *       runs went, where it sits in the tree and among its siblings - so the copy starts afresh. A project that marks
 *       one of them required gets the original's value, since ALM refuses the create without it;</li>
 *   <li>the entity's comment field: a thread of notes about the original, not part of the record's content;</li>
 *   <li>virtual fields: computed on read.</li>
 * </ul>
 * Children other than a test's steps and parameters are not copied: not a requirement's sub-requirements, not a
 * test set's instances, not attachments or links. One record, one request each, through the ordinary write path.
 */
@Service
public class DuplicateService {

    static final Set<String> DUPLICABLE = Set.of("requirements", "tests", "test-sets", "defects");

    static final Set<String> NOT_COPIED = Set.of("id", "ver-stamp", "creation-time", "last-modified", "exec-status",
            "hierarchical-path", "order-id", "req-time");

    /** Sibling names read to pick a free copy name; a folder bigger than this just gets the first candidate. */
    static final int MAX_SIBLINGS = 20_000;

    /**
     * @param record the copy's own create, verbatim - the outcome that decides the HTTP status
     * @param name   the name the copy was given
     */
    public record Result(WriteDto.WriteResponse record, String name, int parametersCopied, int parametersFailed,
                         int stepsCopied, int stepsFailed) {
    }

    private final RecordService records;
    private final AlmEntityClient reads;
    private final AlmMetadataCatalog metadata;

    public DuplicateService(RecordService records, AlmEntityClient reads, AlmMetadataCatalog metadata) {
        this.records = records;
        this.reads = reads;
        this.metadata = metadata;
    }

    public Result duplicate(AlmProjectRef project, String collection, String id) {
        if (!DUPLICABLE.contains(collection)) {
            throw new IllegalArgumentException("'" + collection + "' cannot be duplicated; one of " + DUPLICABLE);
        }
        if (id == null || !id.trim().matches("\\d+")) {
            throw new IllegalArgumentException("id must be a record id");
        }
        String entity = AlmCollections.entityOf(collection);
        AlmEntityPage.AlmEntity source = one(project, collection, id.trim());
        String comment = records.commentField(project, collection).orElse(null);

        Map<String, List<String>> fields = copyable(metadata.fields(project, entity), source, comment);
        String name = freeName(project, collection, source);
        fields.put("name", List.of(name));

        WriteDto.WriteResponse created = records.create(project, collection, fields);
        String newId = created.id();
        if (!"tests".equals(collection) || newId == null || newId.isBlank() || "REJECTED".equals(created.outcome())) {
            return new Result(created, name, 0, 0, 0, 0);
        }

        // Parameters before steps: a step's <<<name>>> token is a reference to one.
        int pOk = 0;
        int pFail = 0;
        for (AlmEntityPage.AlmEntity p : children(project, "test-parameters", id.trim(), "id")) {
            Map<String, List<String>> pf = new LinkedHashMap<>();
            pf.put("parent-id", List.of(newId));
            pf.put("name", p.all("name"));
            pf.put("ref-count", List.of("0")); // required by ALM though metadata says read-only (probe 9)
            putIfPresent(pf, p, "description");
            putIfPresent(pf, p, "default-value");
            if (committed(records.create(project, "test-parameters", pf))) {
                pOk++;
            } else {
                pFail++;
            }
        }

        int sOk = 0;
        int sFail = 0;
        List<FieldDescriptor> stepFields = metadata.fields(project, "design-step");
        for (AlmEntityPage.AlmEntity s : children(project, "design-steps", id.trim(), "step-order")) {
            Map<String, List<String>> sf = copyable(stepFields, s, null);
            sf.put("parent-id", List.of(newId));
            if (committed(records.create(project, "design-steps", sf))) {
                sOk++;
            } else {
                sFail++;
            }
        }
        return new Result(created, name, pOk, pFail, sOk, sFail);
    }

    /** The fields a copy carries: editable, non-virtual, non-empty, not history - see the class javadoc. */
    static Map<String, List<String>> copyable(List<FieldDescriptor> fields, AlmEntityPage.AlmEntity source,
                                              String commentField) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (FieldDescriptor f : fields) {
            String n = f.name();
            if (f.virtual() || n.equals(commentField) || n.startsWith("vc-")) {
                continue;
            }
            boolean history = NOT_COPIED.contains(n);
            boolean copy = (f.editable() && !history) || (history && f.required() && !n.equals("id")
                    && !n.equals("ver-stamp"));
            // parent-id places the copy beside the original; metadata calls it read-only on some entities.
            if (!copy && !n.equals("parent-id")) {
                continue;
            }
            List<String> values = source.all(n).stream().filter(v -> v != null && !v.isEmpty()).toList();
            if (!values.isEmpty()) {
                out.put(n, values);
            }
        }
        return out;
    }

    /** "{name} (copy)", or "(copy 2)", "(copy 3)"... - the first not taken among the original's siblings. */
    private String freeName(AlmProjectRef project, String collection, AlmEntityPage.AlmEntity source) {
        String base = source.first("name").orElse("Untitled");
        String parent = source.first("parent-id").orElse("");
        Set<String> taken = new HashSet<>();
        if (!parent.isBlank() && !"defects".equals(collection)) {
            try {
                for (AlmEntityPage.AlmEntity s : reads.pageAll(project, collection,
                        AlmQuery.none().filter("parent-id", parent).fields("id", "name"), MAX_SIBLINGS)) {
                    s.first("name").ifPresent(n -> taken.add(n.trim().toLowerCase(Locale.ROOT)));
                }
            } catch (IllegalStateException tooMany) {
                // An enormous folder: ALM itself refuses a clashing name, which the caller sees as a rejection.
            }
        }
        for (int n = 1; n <= 99; n++) {
            String candidate = base + (n == 1 ? " (copy)" : " (copy " + n + ")");
            if (!taken.contains(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
        return base + " (copy)";
    }

    private AlmEntityPage.AlmEntity one(AlmProjectRef project, String collection, String id) {
        List<AlmEntityPage.AlmEntity> rows = reads.page(project, collection,
                AlmQuery.none().filter("id", id).pageSize(2)).entities();
        if (rows.isEmpty()) {
            throw new java.util.NoSuchElementException(collection + " " + id + " does not exist");
        }
        return rows.getFirst();
    }

    private List<AlmEntityPage.AlmEntity> children(AlmProjectRef project, String collection, String parentId,
                                                   String orderBy) {
        List<AlmEntityPage.AlmEntity> rows = new ArrayList<>(reads.pageAll(project, collection,
                AlmQuery.none().filter("parent-id", parentId), MAX_SIBLINGS));
        rows.sort(Comparator.comparingDouble(r -> number(r.first(orderBy).orElse(""))));
        return rows;
    }

    private static double number(String s) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return Double.MAX_VALUE;
        }
    }

    private static void putIfPresent(Map<String, List<String>> into, AlmEntityPage.AlmEntity row, String field) {
        List<String> v = row.all(field).stream().filter(x -> x != null && !x.isEmpty()).toList();
        if (!v.isEmpty()) {
            into.put(field, v);
        }
    }

    /** A child counts as copied when ALM committed it or a verified unknown found it. */
    private static boolean committed(WriteDto.WriteResponse r) {
        return "COMMITTED".equals(r.outcome()) || (r.verified() && r.id() != null);
    }
}
