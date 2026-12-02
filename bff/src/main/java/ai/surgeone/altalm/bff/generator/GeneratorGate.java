package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.generator.plan.DateWindows;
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
     * would make "is this plan allowed" depend on a number nobody chose — see {@link #worstCaseRows}.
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
        nonNegative(problems, "testFolders", c.testFolders());
        nonNegative(problems, "testsPerFolder", c.testsPerFolder());
        nonNegative(problems, "requirements", c.requirements());
        nonNegative(problems, "requirementFanout", c.requirementFanout());
        nonNegative(problems, "releaseFolders", c.releaseFolders());
        nonNegative(problems, "releasesPerFolder", c.releasesPerFolder());
        nonNegative(problems, "cyclesPerRelease", c.cyclesPerRelease());
        nonNegative(problems, "milestonesPerRelease", c.milestonesPerRelease());
        nonNegative(problems, "designStepsPerTest", c.designStepsPerTest());
        nonNegative(problems, "parametersPerTest", c.parametersPerTest());
        nonNegative(problems, "defects", c.defects());
        nonNegative(problems, "testSetFolders", c.testSetFolders());
        nonNegative(problems, "testSetsPerFolder", c.testSetsPerFolder());
        nonNegative(problems, "instancesPerSet", c.instancesPerSet());
        nonNegative(problems, "runsPerInstance", c.runsPerInstance());
        if (c.runsPerInstance() > 1) {
            problems.add("runsPerInstance can be 0 or 1: every status write on an instance creates another run "
                    + "(probe 49), so a second run could not be told apart from the first on resume");
        }
        if (c.runsPerInstance() > 0 && c.instancesPerSet() <= 0) {
            problems.add("runsPerInstance needs instances: set instancesPerSet");
        }
        if (c.testSetsPerFolder() > 0 && c.testSetFolders() <= 0) {
            problems.add("testSetsPerFolder needs at least one test-set folder: ALM's root holds folders, not sets");
        }
        if (c.instancesPerSet() > 0 && Math.max(0, c.testSets()) == 0) {
            problems.add("instancesPerSet needs at least one test set");
        }
        if (c.instancesPerSet() > 0 && c.instancesPerSet() > Math.max(0, c.tests())) {
            problems.add("instancesPerSet cannot exceed the run's tests: every instance in a set is a different "
                    + "generated test (a second instance of one test over REST is UNVERIFIED)");
        }
        if ((c.designStepsPerTest() > 0 || c.parametersPerTest() > 0) && Math.max(0, c.tests()) == 0) {
            problems.add("designStepsPerTest and parametersPerTest need at least one test");
        }
        if (c.testsPerFolder() > 0 && c.testFolders() == 0) {
            // Not silently zero tests: ALM refuses a test in the root subject folder (probe 38), so
            // the operator asked for something that cannot be placed, and should be told.
            problems.add("testsPerFolder needs at least one test folder — ALM refuses tests in the "
                    + "root subject folder");
        }
        if (c.requirementDepth() < 1 || c.requirementDepth() > MAX_REQUIREMENT_DEPTH) {
            problems.add("requirementDepth must be between 1 and " + MAX_REQUIREMENT_DEPTH);
        } else if (c.requirementDepth() > 1 && c.requirementFanout() < 1) {
            problems.add("a requirement tree deeper than 1 needs requirementFanout of at least 1");
        } else if (c.requirementDepth() == 1 && c.requirementFanout() > 0) {
            problems.add("requirementFanout has no effect with requirementDepth 1 — set a depth or drop it");
        }
        if (c.releasesPerFolder() > 0 && c.releaseFolders() == 0) {
            // A release directly under the release root is UNVERIFIED (probe 43 created one only in a
            // folder), so it is refused like a test at the root rather than sent to find out.
            problems.add("releasesPerFolder needs at least one release folder");
        }
        if ((c.cyclesPerRelease() > 0 || c.milestonesPerRelease() > 0) && Math.max(0, c.releases()) == 0) {
            problems.add("cyclesPerRelease and milestonesPerRelease need at least one release");
        }
        if (c.cyclesPerRelease() > DateWindows.MAX_CHILDREN || c.milestonesPerRelease() > DateWindows.MAX_CHILDREN) {
            problems.add("at most " + DateWindows.MAX_CHILDREN + " cycles and " + DateWindows.MAX_CHILDREN
                    + " milestones per release");
        }
        double d = plan.density().coveragePerRequirement();
        if (Double.isNaN(d) || d < 0 || d > 1) {
            problems.add("coveragePerRequirement must be between 0 and 1");
        }
        double t = plan.density().tracesPerRequirement();
        if (Double.isNaN(t) || t < 0 || t > 1) {
            problems.add("tracesPerRequirement must be between 0 and 1");
        } else if (t > 0 && c.requirementsTotal() < 2) {
            problems.add("tracesPerRequirement needs at least two requirements to trace between");
        }
        double sp = plan.density().stepParameterDensity();
        if (Double.isNaN(sp) || sp < 0 || sp > 1) {
            problems.add("stepParameterDensity must be between 0 and 1");
        } else if (sp > 0 && (c.designStepsPerTest() <= 0 || c.parametersPerTest() <= 0)) {
            problems.add("stepParameterDensity needs design steps and parameters on each test");
        }
        double dl = plan.density().defectLinkDensity();
        if (Double.isNaN(dl) || dl < 0 || dl > 1) {
            problems.add("defectLinkDensity must be between 0 and 1");
        } else if (dl > 0 && c.defects() <= 0) {
            problems.add("defectLinkDensity needs at least one defect");
        } else if (dl > 0 && c.defects() == 1 && c.requirementsTotal() == 0 && Math.max(0, c.tests()) == 0) {
            problems.add("defectLinkDensity needs something to link a defect to: another defect, a requirement or a test");
        }
        if (problems.isEmpty()) {
            long worst = worstCaseRows(c, d, t, sp, dl);
            if (worst == 0) {
                problems.add("the plan creates nothing");
            } else if (worst > props.getMaxRowsPerRun()) {
                problems.add("up to " + (worst == Long.MAX_VALUE ? "an unbounded number of" : String.valueOf(worst))
                        + " rows, over alt-alm.generator.max-rows-per-run (" + props.getMaxRowsPerRun() + ")");
            }
        }
        if (!problems.isEmpty()) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID, String.join("; ", problems));
        }
    }

    /** The deepest a requirement tree may be — far past any useful fixture, well short of a URL limit. */
    public static final int MAX_REQUIREMENT_DEPTH = 6;

    private static void nonNegative(List<String> problems, String field, int value) {
        if (value < 0) {
            problems.add(field + " is negative");
        }
    }

    /**
     * Every row the plan could create: the named rows exactly, and the links at their maximum —
     * every leaf covered by {@link PlanResolver#MAX_TESTS_PER_COVERED_REQUIREMENT} tests, every
     * requirement tracing to {@link PlanResolver#MAX_TRACES_PER_REQUIREMENT} others. Saturates at
     * {@link Long#MAX_VALUE} instead of wrapping.
     */
    public static long worstCaseRows(GenerationPlan.Counts c, double coverage, double traces) {
        return worstCaseRows(c, coverage, traces, 0, 0);
    }

    /**
     * {@link #worstCaseRows(GenerationPlan.Counts, double, double)} plus S7: every test's steps and
     * parameters, a step-parameter on every (parameter, step) pair, every defect, and every defect
     * linked {@link PlanResolver#MAX_LINKS_PER_DEFECT} times.
     */
    public static long worstCaseRows(GenerationPlan.Counts c, double coverage, double traces,
                                     double stepParameters, double defectLinks) {
        long tests = Math.max(0, c.tests());
        long reqs = c.requirementsTotal();
        long releases = Math.max(0, c.releases());
        long sum = 0;
        sum = add(sum, Math.max(0, c.testFolders()));
        sum = add(sum, tests);
        sum = add(sum, reqs);
        sum = add(sum, coverage > 0 ? mul(c.requirementLeaves(), Math.min(PlanResolver.MAX_TESTS_PER_COVERED_REQUIREMENT, tests)) : 0);
        sum = add(sum, traces > 0 ? mul(reqs, Math.min(PlanResolver.MAX_TRACES_PER_REQUIREMENT, Math.max(0, reqs - 1))) : 0);
        sum = add(sum, Math.max(0, c.releaseFolders()));
        sum = add(sum, releases);
        sum = add(sum, mul(releases, (long) Math.max(0, c.cyclesPerRelease()) + Math.max(0, c.milestonesPerRelease())));
        long steps = mul(tests, Math.max(0, c.designStepsPerTest()));
        long params = mul(tests, Math.max(0, c.parametersPerTest()));
        sum = add(sum, steps);
        sum = add(sum, params);
        sum = add(sum, stepParameters > 0
                ? mul(tests, mul(Math.max(0, c.designStepsPerTest()), Math.max(0, c.parametersPerTest())))
                : 0);
        long sets = Math.max(0, c.testSets());
        sum = add(sum, Math.max(0, c.testSetFolders()));
        sum = add(sum, sets);
        long instances = mul(sets, Math.min(Math.max(0, c.instancesPerSet()), tests));
        sum = add(sum, instances);
        sum = add(sum, mul(instances, Math.min(Math.max(0, c.runsPerInstance()), 1)));
        long defects = Math.max(0, c.defects());
        sum = add(sum, defects);
        sum = add(sum, defectLinks > 0 ? mul(defects, PlanResolver.MAX_LINKS_PER_DEFECT) : 0);
        return sum;
    }

    private static long add(long a, long b) {
        long r = a + b;
        return r < 0 ? Long.MAX_VALUE : r;
    }

    private static long mul(long a, long b) {
        if (a == 0 || b == 0) {
            return 0;
        }
        return a > Long.MAX_VALUE / b ? Long.MAX_VALUE : a * b;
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
