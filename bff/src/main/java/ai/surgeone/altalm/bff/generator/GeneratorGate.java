package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.PlanResolver;
import ai.surgeone.altalm.bff.generator.plan.RowProblem;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * The generator's safety model in one place (data-generator-spec §2), checked before any ALM call.
 *
 * <p>Four gates, in this order, each a hard refusal rather than a warning:
 * <ol>
 *   <li><strong>The generator allowlist</strong> ({@code alt-alm.generator.allowed-projects}) —
 *       empty by default, so a fresh deployment refuses everything.</li>
 *   <li><strong>Enrolment</strong> — the project must be one this BFF may write at all.</li>
 *   <li><strong>The non-sandbox switch</strong> — on by default since 2026-11-30 (a dev/qa/test
 *       instance; the user's decision), so the allowlist alone decides; off pins the generator to
 *       the sandbox.</li>
 *   <li><strong>The execute switch</strong> — off by default, so planning and dry-run work but
 *       nothing is written. Checked only by {@link #permit}, never for a preview.</li>
 * </ol>
 *
 * <p>{@link #permit} is the only place a {@link WritePermit} is made, and it also refuses a run
 * whose digest differs from the one the operator previewed — so what executes is exactly what was
 * shown, never a re-resolution against metadata that changed in between — and refuses a run whose
 * current preview reports any problem at all.
 *
 * <p>Makes no ALM call of its own: a refused plan costs zero requests (acceptance criterion 1).
 */
@Component
public class GeneratorGate {

    private final GeneratorProperties props;
    private final AlmAccessPolicy policy;
    private final Set<AlmProjectRef> allowed;

    public GeneratorGate(GeneratorProperties props, AlmAccessPolicy policy) {
        this.props = props;
        this.policy = policy;
        this.allowed = Collections.unmodifiableSet(resolveAllowlist(props.getAllowedProjects(), policy));
        if (props.getPrefix() == null || !props.getPrefix().matches("^ALTALM-[A-Z0-9-]+$")) {
            // The provenance marker is what cleanup and every human search key on; one that does not
            // start ALTALM- would make generated records indistinguishable from real ones.
            throw new IllegalStateException(
                    "alt-alm.generator.prefix must match ^ALTALM-[A-Z0-9-]+$ (upper-case letters, digits, hyphens)");
        }
        if (props.getMaxRowsPerRun() < 1) {
            throw new IllegalStateException("alt-alm.generator.max-rows-per-run must be at least 1");
        }
    }

    /**
     * Fails startup on an allowlist entry that is malformed or names a project this BFF has not
     * enrolled — a generator target nobody can reach is a typo, and a silent one would read as
     * "allowlisted" while every run is refused. Messages name the property and the position, never
     * the value: entries identify other teams' projects.
     */
    private static Set<AlmProjectRef> resolveAllowlist(List<String> entries, AlmAccessPolicy policy) {
        Set<AlmProjectRef> out = new LinkedHashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            String raw = entries.get(i) == null ? "" : entries.get(i).trim();
            if (raw.isEmpty()) {
                continue;
            }
            if (raw.equals(GeneratorProperties.ENROLLED)) {
                out.addAll(policy.readableProjects());
                continue;
            }
            AlmProjectRef ref;
            if (raw.equals(GeneratorProperties.SANDBOX)) {
                ref = policy.sandbox();
            } else {
                try {
                    ref = AlmProjectRef.parse(raw);
                } catch (IllegalArgumentException e) {
                    throw new IllegalStateException("alt-alm.generator.allowed-projects[" + i
                            + "] must be 'DOMAIN/PROJECT', '" + GeneratorProperties.SANDBOX + "' or '"
                            + GeneratorProperties.ENROLLED + "'");
                }
            }
            if (!policy.readableProjects().contains(ref)) {
                throw new IllegalStateException("alt-alm.generator.allowed-projects[" + i
                        + "] names a project that is not enrolled in alt-alm.alm.readable-projects");
            }
            out.add(ref);
        }
        return out;
    }

    /**
     * Gates 1–3: may this project be planned against (previewed) at all?
     *
     * @return the project, for chaining
     * @throws GeneratorRefusedException naming the first gate that failed
     */
    public AlmProjectRef requirePlannable(AlmProjectRef project) {
        if (project == null || !allowed.contains(project)) {
            throw refused(Refusal.Code.NOT_ALLOWLISTED, project,
                    "is not on alt-alm.generator.allowed-projects");
        }
        if (!policy.isWritable(project)) {
            throw refused(Refusal.Code.NOT_ENROLLED, project, "is not enrolled for writes");
        }
        if (!policy.isSandbox(project) && !props.isAllowNonSandbox()) {
            throw refused(Refusal.Code.NON_SANDBOX, project,
                    "is not the sandbox, and alt-alm.generator.allow-non-sandbox is off");
        }
        return project;
    }

    /**
     * All four gates, with no digest and no ALM call: may a run or cleanup be <em>started</em> here
     * at all? The HTTP layer asks this first, so EXECUTE_DISABLED is answered before any metadata
     * is loaded rather than after a round of reads that could only end in that refusal.
     *
     * @return the project, for chaining
     */
    public AlmProjectRef requireRunnable(AlmProjectRef project) {
        requirePlannable(project);
        if (!props.isExecuteEnabled()) {
            throw refused(Refusal.Code.EXECUTE_DISABLED, project,
                    "dry-run only: alt-alm.generator.execute-enabled is off");
        }
        return project;
    }

    /**
     * All four gates, the digest check and the problem check: the only way to obtain a
     * {@link WritePermit}.
     *
     * <p>Takes the preview <em>as rendered now</em>, not just its digest, because two things must be
     * true of it and only one of them is captured by the digest:
     * <ul>
     *   <li>it is the run the operator approved — its digest equals the one they were shown
     *       (PLAN_CHANGED otherwise);</li>
     *   <li>⚠️ it has <strong>zero problems</strong> (PLAN_INVALID otherwise). A problem is something
     *       knowably wrong with a row — an unknown subtype, a field the validator refuses — and
     *       executing anyway sends rows the BFF already expects to fail, halting the run part-way
     *       through a half-built tree. The digest does not cover this: validator problems depend on
     *       field metadata, which the context fingerprint does not include, so a customization
     *       change can add a problem without moving the digest. Hence the <em>current</em>
     *       preview's problems, never the remembered ones.</li>
     * </ul>
     *
     * @param previewedDigest the digest the operator saw in the dry-run preview (for a resume, the
     *                        digest the run's manifest header recorded)
     * @param current         the run re-resolved and re-rendered now, against freshly loaded
     *                        metadata. Its run id becomes the permit's
     */
    public WritePermit permit(AlmProjectRef project, String previewedDigest, DryRunPreview current) {
        requirePlannable(project);
        if (!props.isExecuteEnabled()) {
            throw refused(Refusal.Code.EXECUTE_DISABLED, project,
                    "dry-run only: alt-alm.generator.execute-enabled is off");
        }
        if (current == null) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID, "a current preview is required");
        }
        if (current.runId() == null || current.runId().isBlank()) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID, "a run id is required");
        }
        if (previewedDigest == null || !previewedDigest.equals(current.digest())) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_CHANGED,
                    "the run no longer matches the preview that was approved — preview it again");
        }
        if (!current.problems().isEmpty()) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID,
                    "the preview reports " + current.problems().size() + " problem(s), and a run "
                            + "executes only when its preview has none — first: "
                            + describe(current.problems().getFirst()));
        }
        return new WritePermit(project, current.runId(), current.digest());
    }

    /**
     * The permit for a <em>cleanup</em> (P4a S4): all four gates and the same confirm-what-you-saw
     * rule as {@link #permit} — the set of rows the cleanup would delete <em>now</em> must be exactly
     * the set the operator was shown (PLAN_CHANGED otherwise). A deletion is a write, so the execute
     * switch applies to it too.
     *
     * @param previewedDigest the digest of the cleanup preview the operator approved
     * @param runId           the run being cleaned up
     * @param currentDigest   the digest of the cleanup preview re-taken now
     */
    public WritePermit permitCleanup(AlmProjectRef project, String previewedDigest, String runId,
                                     String currentDigest) {
        requirePlannable(project);
        if (!props.isExecuteEnabled()) {
            throw refused(Refusal.Code.EXECUTE_DISABLED, project,
                    "dry-run only: alt-alm.generator.execute-enabled is off");
        }
        if (runId == null || runId.isBlank()) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID, "a run id is required");
        }
        if (currentDigest == null || previewedDigest == null || !previewedDigest.equals(currentDigest)) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_CHANGED,
                    "the rows to delete no longer match the cleanup preview that was approved — preview it again");
        }
        return new WritePermit(project, runId, currentDigest);
    }

    /**
     * Re-checks a permit immediately before a write — defence in depth, since a permit outlives the
     * moment it was minted. Gates 1–3 plus the execute switch; the digest was settled at minting.
     *
     * @throws GeneratorRefusedException naming the first gate that now fails
     */
    public void requireExecutable(WritePermit permit) {
        if (permit == null) {
            throw new GeneratorRefusedException(Refusal.Code.EXECUTE_DISABLED, "no write permit");
        }
        requirePlannable(permit.project());
        if (!props.isExecuteEnabled()) {
            throw refused(Refusal.Code.EXECUTE_DISABLED, permit.project(),
                    "dry-run only: alt-alm.generator.execute-enabled is off");
        }
    }

    /** One problem, for a refusal detail. Problems name rows and fields, never projects. */
    private static String describe(RowProblem p) {
        return p.nodeKey() + (p.field() == null || p.field().isEmpty() ? "" : "." + p.field())
                + " " + p.code();
    }

    /**
     * Refuses a plan that is malformed before anything is read for it — PLAN_INVALID, with every
     * problem in one message so an operator is not sent round the loop once per field.
     *
     * <p>⚠️ The row limit is checked against the <strong>worst case</strong>, not the expected
     * count: coverage is drawn from the seed, and a limit that held for one seed and not another
     * would make "is this plan allowed" depend on a number nobody chose. Worst case is every
     * requirement covered by {@link PlanResolver#MAX_TESTS_PER_COVERED_REQUIREMENT} tests.
     *
     * <p>Does not look at the seed: a preview may assign one ({@link GenerationPlan#withAssignedSeed}).
     * Execution checks it separately with {@link #requireSeed}.
     */
    public void checkPlan(GenerationPlan plan) {
        if (plan == null) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID, "a plan is required");
        }
        GenerationPlan.Counts c = plan.counts();
        List<String> problems = new java.util.ArrayList<>();
        if (c.testFolders() < 0) {
            problems.add("testFolders is negative");
        }
        if (c.testsPerFolder() < 0) {
            problems.add("testsPerFolder is negative");
        }
        if (c.requirements() < 0) {
            problems.add("requirements is negative");
        }
        if (c.testsPerFolder() > 0 && c.testFolders() == 0) {
            // Not silently zero tests: ALM refuses a test in the root subject folder (probe 38), so
            // the operator asked for something that cannot be placed, and should be told.
            problems.add("testsPerFolder needs at least one test folder — ALM refuses tests in the "
                    + "root subject folder");
        }
        double d = plan.density().coveragePerRequirement();
        if (Double.isNaN(d) || d < 0 || d > 1) {
            problems.add("coveragePerRequirement must be between 0 and 1");
        }
        if (problems.isEmpty()) {
            long tests = Math.max(0, c.tests());
            long folders = Math.max(0, c.testFolders());
            long reqs = Math.max(0, c.requirements());
            long coverage = d > 0 ? reqs * Math.min(PlanResolver.MAX_TESTS_PER_COVERED_REQUIREMENT, tests) : 0;
            long worst = folders + tests + reqs + coverage;
            if (worst == 0) {
                problems.add("the plan creates nothing");
            } else if (worst > props.getMaxRowsPerRun()) {
                problems.add("up to " + worst + " rows, over alt-alm.generator.max-rows-per-run ("
                        + props.getMaxRowsPerRun() + ")");
            }
        }
        if (!problems.isEmpty()) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID, String.join("; ", problems));
        }
    }

    /**
     * The plan's seed, or MISSING_SEED. For execution and resume: what runs must be what was
     * previewed, and the preview echoed the seed it used — a run that quietly drew a fresh one would
     * be a different run with the approved run's name on it.
     */
    public long requireSeed(GenerationPlan plan) {
        if (plan == null || plan.seed() == null) {
            throw new GeneratorRefusedException(Refusal.Code.MISSING_SEED,
                    "a seed is required — use the one the preview echoed");
        }
        return plan.seed();
    }

    /** Whether execution is switched on — for the UI, which must not offer Run when it is not. */
    public boolean executeEnabled() {
        return props.isExecuteEnabled();
    }

    /** The allowlist as resolved at startup (pseudonymise before showing). */
    public Set<AlmProjectRef> allowedProjects() {
        return allowed;
    }

    public GeneratorProperties properties() {
        return props;
    }

    private static GeneratorRefusedException refused(Refusal.Code code, AlmProjectRef project, String what) {
        String who = project == null ? "No project" : project.pseudonym();
        return new GeneratorRefusedException(code, who + " " + what);
    }
}
