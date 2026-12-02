package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmList;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.generator.plan.CanonicalJson;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Everything about one project that a plan is resolved against, read strictly and frozen.
 *
 * <p>A plan resolved against this is reproducible only while this is. So every collection here is
 * <strong>normalised to a deterministic order</strong> at construction (types by id, lists by id,
 * maps sorted by key) — the resolver picks from these lists by index, and an order that followed a
 * server's or a hash map's whim would make the same seed pick different subtypes on different days.
 *
 * <p>{@link #fingerprint} is a SHA-256 over the canonical form of all of it, including the project's
 * identity, and it goes into the run's digest. That is how {@code GeneratorGate.permit} notices that
 * a project's customization changed between preview and execute: the rows might be byte-identical,
 * but they were approved against a different set of subtypes, lists or link columns.
 *
 * @param project          which project — never rendered except by pseudonym
 * @param rootIds          tree collection → root id, e.g. {@code requirements → 0}. Discovered with
 *                         {@code {parent-id[-1]}} first and {@code {parent-id[0]}} as the fallback
 *                         (probe 15; probe 42 re-confirmed {@code test-folders} needs the fallback)
 * @param requirementTypes requirement subtypes; never empty, at least one with direct coverage
 * @param testTypes        test subtypes. May be empty, in which case the plan's subtype is sent
 *                         unvalidated and {@link #unverified} says so. Probe 42 found 18 on the
 *                         sandbox once the parser read the {@code {"types":{"type":[…]}}} shape
 * @param lists            lookup lists by id
 * @param linkShapes       link collection → the write shape this project's relation metadata gives
 *                         it, derived through {@code LinkShapes}, never hand-built (ADR 0005)
 * @param unverified       assumptions the loader had to make, for the preview to show
 * @param users            the project's active users' logins, sorted — the only values a defect's
 *                         {@code detected-by} may take (S7). ⚠️ Personal data: hashed into the
 *                         fingerprint, never logged
 * @param defectLookups    the defect's LookupList fields: name → bound list and required flag (S7)
 * @param fingerprint      SHA-256 of everything above
 */
public record ProjectContext(AlmProjectRef project, Map<String, String> rootIds,
                             List<AlmEntityType> requirementTypes, List<AlmEntityType> testTypes,
                             Map<Integer, AlmList> lists, Map<String, TabDto.Link> linkShapes,
                             List<String> unverified, List<String> users,
                             Map<String, LookupField> defectLookups, String fingerprint) {

    /**
     * One LookupList field of an entity, as the generator needs it.
     *
     * @param listId   the bound list; 0 when unbound
     * @param required whether the field's metadata says a create must carry it
     */
    public record LookupField(int listId, boolean required) {
    }

    /** The link-shape key for defect links towards one far-end collection: {@code defect-links>tests}. */
    public static String defectLinkKey(String targetCollection) {
        return "defect-links>" + targetCollection;
    }

    /** Subtypes in id order: numeric ids numerically, then anything else as text. */
    static final Comparator<AlmEntityType> BY_ID = Comparator
            .comparing((AlmEntityType t) -> !isNumber(t.id()))
            .thenComparing(t -> isNumber(t.id()) ? Long.parseLong(t.id()) : 0L)
            .thenComparing(AlmEntityType::id);

    public ProjectContext {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(fingerprint, "fingerprint");
        rootIds = java.util.Collections.unmodifiableSortedMap(new TreeMap<>(rootIds));
        requirementTypes = requirementTypes.stream().sorted(BY_ID).toList();
        testTypes = testTypes.stream().sorted(BY_ID).toList();
        lists = java.util.Collections.unmodifiableSortedMap(new TreeMap<>(lists));
        linkShapes = java.util.Collections.unmodifiableSortedMap(new TreeMap<>(linkShapes));
        unverified = List.copyOf(unverified);
        users = users == null ? List.of() : users.stream().sorted().distinct().toList();
        defectLookups = java.util.Collections.unmodifiableSortedMap(
                new TreeMap<>(defectLookups == null ? Map.of() : defectLookups));
    }

    /**
     * Builds a context and computes its fingerprint — the only way the loader and the golden-file
     * fixture make one, so both fingerprint by the same rule.
     */
    public static ProjectContext of(AlmProjectRef project, Map<String, String> rootIds,
                                    List<AlmEntityType> requirementTypes,
                                    List<AlmEntityType> testTypes, Map<Integer, AlmList> lists,
                                    Map<String, TabDto.Link> linkShapes, List<String> unverified,
                                    List<String> users, Map<String, LookupField> defectLookups) {
        ProjectContext unsigned = new ProjectContext(project, rootIds, requirementTypes, testTypes,
                lists, linkShapes, unverified, users, defectLookups, "");
        return new ProjectContext(project, rootIds, requirementTypes, testTypes, lists, linkShapes,
                unverified, users, defectLookups,
                CanonicalJson.sha256(CanonicalJson.write(unsigned.fingerprintModel())));
    }

    /** A pre-S7 context: no users, no defect lookups. */
    public static ProjectContext of(AlmProjectRef project, Map<String, String> rootIds,
                                    List<AlmEntityType> requirementTypes,
                                    List<AlmEntityType> testTypes, Map<Integer, AlmList> lists,
                                    Map<String, TabDto.Link> linkShapes, List<String> unverified) {
        return of(project, rootIds, requirementTypes, testTypes, lists, linkShapes, unverified,
                List.of(), Map.of());
    }

    /** P6's defect-link far end; see {@link #fingerprintModel} for why its shape is not signed. */
    public static final String RUNS = "runs";

    /** P4b's tree; see {@link #fingerprintModel} for why it is not signed. */
    public static final String TEST_SET_FOLDERS = "test-set-folders";

    /** The root id of one tree. */
    public String rootId(String collection) {
        String id = rootIds.get(collection);
        if (id == null) {
            throw new IllegalStateException("no root loaded for " + collection);
        }
        return id;
    }

    /** Requirement subtypes that may be covered by a test directly — the only ones S2 plans. */
    public List<AlmEntityType> directlyCoverableRequirementTypes() {
        return requirementTypes.stream()
                .filter(t -> t.hasDirectCoverage().orElse(false))
                .toList();
    }

    /**
     * What the fingerprint is computed over. ⚠️ Includes the domain and project: the fingerprint
     * (and so the digest) must differ between two projects with identical customization, or a
     * preview of one would digest-match a run against the other. It is a SHA-256 mixed with every
     * list and subtype, so it does not disclose the name.
     */
    Map<String, Object> fingerprintModel() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("domain", project.domain());
        m.put("project", project.project());
        // ⚠️ The test-set root (P4b) is left OUT of the fingerprint on purpose: every run planned before it
        // existed was signed without it, and adding it would refuse to resume all of them. It is signed where
        // it is used instead: the resolver writes its id INTO each test-set folder node as a literal, so a plan
        // with test sets carries it in its digest and a moved root changes that digest (review, PR #15).
        TreeMap<String, String> signedRoots = new TreeMap<>(rootIds);
        signedRoots.remove(TEST_SET_FOLDERS);
        m.put("rootIds", signedRoots);
        m.put("requirementTypes", types(requirementTypes));
        m.put("testTypes", types(testTypes));
        List<Object> ls = new ArrayList<>();
        lists.values().forEach(l -> {
            Map<String, Object> lm = new LinkedHashMap<>();
            lm.put("id", l.id());
            lm.put("name", l.name());
            lm.put("items", l.items().stream()
                    .map(i -> (Object) List.of(i.value(), String.valueOf(i.logicalName())))
                    .toList());
            ls.add(lm);
        });
        m.put("lists", ls);
        Map<String, Object> shapes = new TreeMap<>();
        linkShapes.forEach((k, v) -> shapes.put(k, shape(v)));
        // ⚠️ P6: the defect -> run shape is left out for the same reason as the test-set root - every run planned
        // before it existed was signed without it. It is signed where it is used: each defect -> run link node
        // carries the shape's fields, so the digest of a plan that links a failed run covers it.
        shapes.remove(defectLinkKey(RUNS));
        m.put("linkShapes", shapes);
        m.put("unverified", unverified);
        // Only when present, so a context without them fingerprints exactly as it did before S7.
        if (!users.isEmpty()) {
            m.put("users", users);
        }
        if (!defectLookups.isEmpty()) {
            Map<String, Object> dl = new TreeMap<>();
            defectLookups.forEach((f, l) -> dl.put(f, List.of(l.listId(), l.required())));
            m.put("defectLookups", dl);
        }
        return m;
    }

    private static List<Object> types(List<AlmEntityType> types) {
        List<Object> out = new ArrayList<>();
        for (AlmEntityType t : types) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.id());
            m.put("name", t.name());
            m.put("hasDirectCoverage", t.hasDirectCoverage().orElse(null));
            out.add(m);
        }
        return out;
    }

    static Map<String, Object> shape(TabDto.Link l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("collection", l.collection());
        m.put("ownerField", l.ownerField());
        m.put("targetField", l.targetField());
        m.put("fixed", new TreeMap<>(l.fixed()));
        return m;
    }

    private static boolean isNumber(String s) {
        if (s == null || s.isEmpty() || s.length() > 18) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
