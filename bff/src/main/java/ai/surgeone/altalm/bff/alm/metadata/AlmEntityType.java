package ai.surgeone.altalm.bff.alm.metadata;

import java.util.Objects;
import java.util.Optional;

/**
 * One subtype of an entity, from {@code customization/entities/{entity}/types}.
 *
 * <p>This is what a {@code type-id} field's value refers to — the third of the three mechanisms a
 * "field with choices" can use, and the one that looks least like the other two.
 *
 * <p>⚠️ <strong>Corrected 2026-11-30 (probe 42):</strong> this used to say only {@code requirement}
 * has subtypes and that {@code test} returns an empty list. Wrong — {@code test} has 18
 * ({@code MANUAL}, {@code QUICKTEST_TEST}, …) in a differently nested payload the parser did not
 * read, so the empty list was a parser artifact recorded as a server fact. {@code test-set} and
 * {@code run} were reported empty by the same parser and are UNVERIFIED until re-read.
 * {@code defect}'s types endpoint returns <strong>HTTP 500</strong> — so asking unconditionally
 * fires a failing request on every defect opened, forever, since a failed metadata load is
 * deliberately not cached.
 *
 * @param id                the value a {@code type-id} field stores
 * @param name              display name, e.g. {@code Folder}, {@code Functional}
 * @param hasDirectCoverage whether a record of this subtype may be covered by tests directly —
 *                          the payload's {@code has-direct-coverage} {@code "Y"}/{@code "N"}. On the
 *                          captured requirement types it is {@code N} for Folder, Group and Business
 *                          and {@code Y} for the rest. Added for the record generator (P4a S2),
 *                          which must not plan a {@code requirement-coverage} row against a subtype
 *                          that refuses one. <strong>Empty means the payload did not say</strong>
 *                          (absent, null, or a value other than Y/N) — never read that as "no",
 *                          because a per-project customization this parser has not seen is exactly
 *                          where a wrong default would hide
 */
public record AlmEntityType(String id, String name, Optional<Boolean> hasDirectCoverage,
                            String riskAnalysisType) {

    /** {@code risk-analysis-type} 2: an analysis requirement — Folder and Group in the sandbox (#18). */
    public static final String RISK_ANALYSIS = "2";
    /** {@code risk-analysis-type} 1: an assessment requirement — Functional, Business, Testing, … (#17). */
    public static final String RISK_ASSESSMENT = "1";

    public AlmEntityType {
        hasDirectCoverage = Objects.requireNonNullElse(hasDirectCoverage, Optional.empty());
        // ALM's own per-type flag (customization/entities/requirement/types). "" when absent: an
        // unknown type is neither kind, rather than a guess in either direction.
        riskAnalysisType = riskAnalysisType == null ? "" : riskAnalysisType;
    }

    /** A subtype read before the RBT flag was parsed. */
    public AlmEntityType(String id, String name, Optional<Boolean> hasDirectCoverage) {
        this(id, name, hasDirectCoverage, "");
    }

    /**
     * A subtype whose coverage flag is unknown. Kept so call sites that predate the flag — and
     * tests that hand-build a type — compile unchanged.
     */
    public AlmEntityType(String id, String name) {
        this(id, name, Optional.empty());
    }
}
