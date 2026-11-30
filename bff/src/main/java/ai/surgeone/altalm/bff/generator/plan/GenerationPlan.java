package ai.surgeone.altalm.bff.generator.plan;

import java.security.SecureRandom;
import java.time.LocalDate;

/**
 * What the operator asked for — declarative, never code (data-generator-spec §3).
 *
 * <p>S2's walking skeleton only: test-folders, tests under them, a flat set of requirements under
 * the requirement root, and requirement-coverage between the two. Later slices add fields here;
 * every addition is part of the digest the moment it influences a node.
 *
 * @param domain  target domain, as configured; resolved to an {@code AlmProjectRef} by the caller
 * @param project target project
 * @param seed    the one 64-bit seed every stochastic choice derives from. <strong>Nullable</strong>:
 *                spec §3 allows "user-supplied or generator-assigned and echoed back". A preview
 *                assigns one with {@link #withAssignedSeed}; execution must be handed the seed the
 *                preview echoed, which {@code GeneratorGate.requireSeed} enforces
 * @param counts  how many of each thing
 * @param density how densely the branches are joined
 * @param options knobs that are neither counts nor densities
 */
public record GenerationPlan(String domain, String project, Long seed, Counts counts,
                             Density density, Options options) {

    public GenerationPlan {
        counts = counts == null ? new Counts(0, 0, 0) : counts;
        density = density == null ? new Density(0) : density;
        options = options == null ? Options.defaults() : options;
    }

    /**
     * @param testFolders    folders created directly under the test-folder root
     * @param testsPerFolder tests created in <em>each</em> of those folders. ⚠️ Never under the root
     *                       itself: ALM refuses a test in the root subject folder (probe 38), so a
     *                       plan with tests and no folders is invalid rather than silently empty
     * @param requirements   requirements created flat under the requirement root
     */
    public record Counts(int testFolders, int testsPerFolder, int requirements) {

        /** Tests in the whole run. Long: two configured ints multiplied must not wrap. */
        public long tests() {
            return (long) testFolders * testsPerFolder;
        }
    }

    /**
     * @param coveragePerRequirement probability, in [0,1], that a requirement is covered by at least
     *                               one test. A covered requirement is linked to between 1 and
     *                               {@link PlanResolver#MAX_TESTS_PER_COVERED_REQUIREMENT} distinct
     *                               tests. Spec §7's default band is 0.6–0.8
     */
    public record Density(double coveragePerRequirement) {
    }

    /**
     * @param testSubtypeId the {@code subtype-id} every generated test carries. Default
     *                      {@code MANUAL} (probe 4's verified create body). Validated against the
     *                      project's test subtypes when ALM lists any (probe 42: the sandbox lists
     *                      18), and recorded as unverified when it lists none
     * @param dateAnchor    the "today" every generated date is relative to. Null until a preview
     *                      stamps it — the resolver is pure and reads no clock — and from then on
     *                      part of the digest, so a run executed after midnight is still the run
     *                      that was previewed
     */
    public record Options(String testSubtypeId, LocalDate dateAnchor) {

        public static final String DEFAULT_TEST_SUBTYPE = "MANUAL";

        public Options {
            testSubtypeId = testSubtypeId == null || testSubtypeId.isBlank()
                    ? DEFAULT_TEST_SUBTYPE
                    : testSubtypeId;
        }

        public static Options defaults() {
            return new Options(DEFAULT_TEST_SUBTYPE, null);
        }
    }

    /**
     * This plan with a seed, assigning one when the operator gave none.
     *
     * <p>⚠️ From {@code SecureRandom}, never the clock: spec §3 forbids reseeding from wall-clock
     * time, and a time-derived seed would make two previews in the same millisecond identical while
     * looking random. The assigned seed is echoed in the preview so the run can be replayed.
     */
    public GenerationPlan withAssignedSeed(SecureRandom random) {
        return seed != null ? this : new GenerationPlan(domain, project, random.nextLong(), counts,
                density, options);
    }

    /** This plan with its date anchor stamped — done once, by whoever renders the preview. */
    public GenerationPlan withDateAnchor(LocalDate anchor) {
        return new GenerationPlan(domain, project, seed, counts, density,
                new Options(options.testSubtypeId(), anchor));
    }
}
