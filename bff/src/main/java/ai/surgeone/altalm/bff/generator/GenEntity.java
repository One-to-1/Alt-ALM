package ai.surgeone.altalm.bff.generator;

/**
 * The CLOSED list of collections the generator may create in. Anything not here, it cannot write —
 * a test-set, a run, a project's users — however a plan is phrased.
 *
 * <p>Grows slice by slice (P4a build plan), each entry only once a probe has verified its write.
 *
 * @param collection the REST collection
 * @param entity     the Core entity type (the body's {@code Type})
 * @param code       the short tag in generated names, e.g. {@code REQ} in {@code ALTALM-GEN-8f3a1c-REQ-014};
 *                   null for nameless link entities
 * @param named      whether the entity has a user-facing {@code name} to carry the provenance prefix.
 *                   A nameless entity's provenance is transitive: every endpoint it references must
 *                   itself be a record created in the same run (data-generator-spec §2.5)
 */
public enum GenEntity {

    TEST_FOLDER("test-folders", "test-folder", "TFLD", true),
    TEST("tests", "test", "TEST", true),
    REQUIREMENT("requirements", "requirement", "REQ", true),
    REQ_COVERAGE("requirement-coverages", "requirement-coverage", null, false),
    // S6 (probe 43): the release branch, and requirement-to-requirement traceability.
    RELEASE_FOLDER("release-folders", "release-folder", "RFLD", true),
    RELEASE("releases", "release", "REL", true),
    RELEASE_CYCLE("release-cycles", "release-cycle", "CYC", true),
    MILESTONE("milestones", "milestone", "MS", true),
    REQ_TRACE("req-traces", "req-trace", null, false);

    private final String collection;
    private final String entity;
    private final String code;
    private final boolean named;

    GenEntity(String collection, String entity, String code, boolean named) {
        this.collection = collection;
        this.entity = entity;
        this.code = code;
        this.named = named;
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

    public boolean named() {
        return named;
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
