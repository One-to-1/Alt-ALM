package ai.surgeone.altalm.bff.generator.plan;

/**
 * Something knowably wrong with a planned row, or with the plan as a whole — reported, not thrown.
 *
 * <p>A preview's job is to show the operator everything that would go wrong, at once, before
 * anything is written. Throwing on the first problem would show one and hide the rest, and would
 * turn "this option is not a subtype this project has" into an error page instead of a line in the
 * preview the operator can act on.
 *
 * @param nodeKey the node, e.g. {@code TEST-004}, or {@link #PLAN} for a plan-level problem
 * @param field   the field (or plan option) concerned; empty for a whole-row problem
 * @param code    stable, machine-readable — the validator's codes, plus the resolver's own
 * @param detail  one line for a human
 */
public record RowProblem(String nodeKey, String field, String code, String detail) {

    /** The {@code nodeKey} of a problem that belongs to the plan rather than to one row. */
    public static final String PLAN = "plan";
}
