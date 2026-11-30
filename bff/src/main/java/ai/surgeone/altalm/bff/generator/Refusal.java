package ai.surgeone.altalm.bff.generator;

/**
 * Why the generator will not do something — a pre-flight decision, never an API failure
 * (data-generator-spec §2.3): a refused run performs zero writes.
 *
 * @param code   which check failed; callers branch on this, never on {@code detail}
 * @param detail one human-readable line. ⚠️ Names projects only by
 *               {@link ai.surgeone.altalm.bff.alm.read.AlmProjectRef#pseudonym()} — real names
 *               identify other teams' projects and must not reach a page or a log
 */
public record Refusal(Code code, String detail) {

    public enum Code {
        NOT_ALLOWLISTED,
        NOT_ENROLLED,
        NON_SANDBOX,
        EXECUTE_DISABLED,
        MISSING_SEED,
        PLAN_INVALID,
        PLAN_CHANGED,
        METADATA_UNAVAILABLE,
        ROOT_UNRESOLVED,
        RUN_EXISTS,
        RUN_IN_PROGRESS,
        PROJECT_MISMATCH
    }

    public Refusal {
        if (code == null) {
            throw new IllegalArgumentException("code is required");
        }
        detail = detail == null ? "" : detail;
    }
}
