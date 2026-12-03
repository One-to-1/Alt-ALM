package ai.surgeone.altalm.bff.generator;

/**
 * The CLOSED list of collections the generator may create in. Anything not here, it cannot write —
 * a test-set, a run, a project's users — however a plan is phrased.
 *
 * <p>Grows slice by slice (P4a build plan), each entry only once a probe has verified its write.
 *
 * <p>Three kinds of row ({@link Kind}): a <strong>named</strong> row carries the provenance prefix in
 * its {@code name}; a <strong>link</strong> row joins two records through a shape derived from
 * relation metadata; a <strong>value</strong> row is nameless and is not a link either — a
 * step-parameter records a value against a test-parameter for one design step (probe 9, probe 44). A
 * nameless row's provenance is transitive: every record it references must itself be a record
 * created in the same run (data-generator-spec §2.5).
 *
 * @param collection the REST collection
 * @param entity     the Core entity type (the body's {@code Type})
 * @param code       the short tag in generated names, e.g. {@code REQ} in {@code ALTALM-GEN-8f3a1c-REQ-014};
 *                   null for nameless entities
 * @param kind       named, link or value
 */
public enum GenEntity {

    TEST_FOLDER("test-folders", "test-folder", "TFLD", Kind.NAMED),
    TEST("tests", "test", "TEST", Kind.NAMED),
    REQUIREMENT("requirements", "requirement", "REQ", Kind.NAMED),
    REQ_COVERAGE("requirement-coverages", "requirement-coverage", null, Kind.LINK),
    // S6 (probe 43): the release branch, and requirement-to-requirement traceability.
    RELEASE_FOLDER("release-folders", "release-folder", "RFLD", Kind.NAMED),
    RELEASE("releases", "release", "REL", Kind.NAMED),
    RELEASE_CYCLE("release-cycles", "release-cycle", "CYC", Kind.NAMED),
    MILESTONE("milestones", "milestone", "MS", Kind.NAMED),
    REQ_TRACE("req-traces", "req-trace", null, Kind.LINK),
    // S7 (probe 44): the test chain and defects.
    DESIGN_STEP("design-steps", "design-step", "STEP", Kind.NAMED),
    TEST_PARAMETER("test-parameters", "test-parameter", "PARAM", Kind.NAMED),
    STEP_PARAMETER("step-parameters", "step-parameter", null, Kind.VALUE),
    DEFECT("defects", "defect", "DEF", Kind.NAMED),
    DEFECT_LINK("defect-links", "defect-link", null, Kind.LINK),
    // P4b (probes 5, 49): the Test Lab branch. An instance is nameless - ALM names it "<test> [n]" - so it is a
    // value row whose provenance is its two ends, a generated test set and a generated test.
    TEST_SET_FOLDER("test-set-folders", "test-set-folder", "SFLD", Kind.NAMED),
    TEST_SET("test-sets", "test-set", "TSET", Kind.NAMED),
    TEST_INSTANCE("test-instances", "test-instance", null, Kind.VALUE),
    /**
     * P4b S2: a run, which cannot be created - only STARTED, by a {@code Not Completed} status write on its
     * instance (probe 49), then given its verdict by a write to the run itself. Nameless; it is found again by
     * its instance ({@code testcycl-id}), and goes with its instance on delete (probe 51).
     */
    RUN("runs", "run", null, Kind.VALUE),
    /**
     * P6: a defect's ATTACHED memo picture (data-generator-spec section 6). Nameless as a row - its file name carries
     * the provenance - and written as an upload plus a description PUT on its defect. It goes with its defect on
     * delete (probe 58), so cleanup never deletes one on its own.
     */
    MEMO_IMAGE("attachments", "attachment", null, Kind.VALUE);

    /** What sort of row an entity is, which decides how it is written and how cleanup recognises it. */
    public enum Kind { NAMED, LINK, VALUE }

    private final String collection;
    private final String entity;
    private final String code;
    private final Kind kind;

    GenEntity(String collection, String entity, String code, Kind kind) {
        this.collection = collection;
        this.entity = entity;
        this.code = code;
        this.kind = kind;
    }

    public String collection() {
        return collection;
    }

    public String entity() {
        return entity;
    }

    public String code() {
        return code;
    }

    public Kind kind() {
        return kind;
    }

    /** Whether the row has a user-facing {@code name} carrying the provenance prefix. */
    public boolean named() {
        return kind == Kind.NAMED;
    }

    /** Whether the row is written through a metadata-derived link shape. */
    public boolean link() {
        return kind == Kind.LINK;
    }

    /** The entry for a REST collection, or empty when the generator may not write there. */
    public static java.util.Optional<GenEntity> ofCollection(String collection) {
        for (GenEntity e : values()) {
            if (e.collection.equals(collection)) {
                return java.util.Optional.of(e);
            }
        }
        return java.util.Optional.empty();
    }
}
