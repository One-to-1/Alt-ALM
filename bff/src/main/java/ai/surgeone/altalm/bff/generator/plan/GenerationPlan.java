package ai.surgeone.altalm.bff.generator.plan;

import java.security.SecureRandom;
import java.time.LocalDate;

/**
 * What the operator asked for — declarative, never code (data-generator-spec §3).
 *
 * <p>S2's walking skeleton — test-folders, tests under them, requirements, and requirement-coverage —
 * widened by S6 with requirement trees, requirement traceability, and the release branch (release
 * folders, releases, cycles, milestones), and by S7 with the test chain (design steps, test
 * parameters, step-parameters) and defects with their links. Every addition is part of the digest the moment it
 * influences a node; one that is absent from an older plan defaults to what that plan meant.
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
     * @param testFolders          folders created directly under the test-folder root
     * @param testsPerFolder       tests created in <em>each</em> of those folders. ⚠️ Never under the
     *                             root itself: ALM refuses a test in the root subject folder (probe 38),
     *                             so a plan with tests and no folders is invalid rather than silently
     *                             empty
     * @param requirements         requirements created directly under the requirement root — the top
     *                             of each requirement tree
     * @param requirementDepth     levels in each requirement tree, the top included: 1 (the default,
     *                             also what 0 means) is S2's flat list. Internal nodes take the
     *                             container subtype; only the deepest level is coverable
     * @param requirementFanout    children of every internal requirement; must be at least 1 when
     *                             {@code requirementDepth} is above 1
     * @param releaseFolders       release folders created directly under the release-folder root
     * @param releasesPerFolder    releases in <em>each</em> of those folders. Like tests, never at the
     *                             root: a release directly under the root folder is UNVERIFIED
     *                             (probe 43 only created one inside a folder)
     * @param cyclesPerRelease     release cycles per release, consecutive and inside its window
     * @param milestonesPerRelease milestones per release, inside its window (probe 43: milestones are
     *                             children of a release, not of a folder)
     * @param designStepsPerTest   design steps on every generated test
     * @param parametersPerTest    test-parameters defined on every generated test (Route A: a direct
     *                             create, no {@code <<<token>>>} in any step - tokens are P5)
     * @param defects              defects, which have no parent and no tree
     * @param testSetFolders       P4b: test-set folders directly under the discovered test-set root
     * @param testSetsPerFolder    test sets in <em>each</em> of those folders (never at the root, like tests)
     * @param instancesPerSet      tests placed in every test set, each a distinct generated test - a second
     *                             instance of one test in one set over REST is UNVERIFIED, so it is never planned
     * @param runsPerInstance      P4b S2: runs started on every generated instance, 0 or 1 - one run per instance
     *                             is what makes a run findable again by its instance alone on resume, because
     *                             every status write on an instance creates another run (probe 49)
     */
    public record Counts(int testFolders, int testsPerFolder, int requirements, int requirementDepth,
                         int requirementFanout, int releaseFolders, int releasesPerFolder,
                         int cyclesPerRelease, int milestonesPerRelease, int designStepsPerTest,
                         int parametersPerTest, int defects, int testSetFolders, int testSetsPerFolder,
                         int instancesPerSet, int runsPerInstance) {

        public Counts {
            // 0 is what an absent JSON member deserialises to; a flat list is what it has always meant.
            requirementDepth = requirementDepth == 0 ? 1 : requirementDepth;
        }

        /** P4b S1's counts: no runs. */
        public Counts(int testFolders, int testsPerFolder, int requirements, int requirementDepth,
                      int requirementFanout, int releaseFolders, int releasesPerFolder,
                      int cyclesPerRelease, int milestonesPerRelease, int designStepsPerTest,
                      int parametersPerTest, int defects, int testSetFolders, int testSetsPerFolder,
                      int instancesPerSet) {
            this(testFolders, testsPerFolder, requirements, requirementDepth, requirementFanout, releaseFolders,
                    releasesPerFolder, cyclesPerRelease, milestonesPerRelease, designStepsPerTest, parametersPerTest,
                    defects, testSetFolders, testSetsPerFolder, instancesPerSet, 0);
        }

        /** S7's counts: no Test Lab branch. */
        public Counts(int testFolders, int testsPerFolder, int requirements, int requirementDepth,
                      int requirementFanout, int releaseFolders, int releasesPerFolder,
                      int cyclesPerRelease, int milestonesPerRelease, int designStepsPerTest,
                      int parametersPerTest, int defects) {
            this(testFolders, testsPerFolder, requirements, requirementDepth, requirementFanout, releaseFolders,
                    releasesPerFolder, cyclesPerRelease, milestonesPerRelease, designStepsPerTest, parametersPerTest,
                    defects, 0, 0, 0);
        }

        /** Test sets in the whole run. */
        public long testSets() {
            return (long) testSetFolders * testSetsPerFolder;
        }

        /** S6's counts: no test chain, no defects. */
        public Counts(int testFolders, int testsPerFolder, int requirements, int requirementDepth,
                      int requirementFanout, int releaseFolders, int releasesPerFolder,
                      int cyclesPerRelease, int milestonesPerRelease) {
            this(testFolders, testsPerFolder, requirements, requirementDepth, requirementFanout,
                    releaseFolders, releasesPerFolder, cyclesPerRelease, milestonesPerRelease, 0, 0, 0);
        }

        /** S2's counts: flat requirements, no release branch. */
        public Counts(int testFolders, int testsPerFolder, int requirements) {
            this(testFolders, testsPerFolder, requirements, 1, 0, 0, 0, 0, 0, 0, 0, 0);
        }

        /** Tests in the whole run. Long: two configured ints multiplied must not wrap. */
        public long tests() {
            return (long) testFolders * testsPerFolder;
        }

        /** Releases in the whole run. */
        public long releases() {
            return (long) releaseFolders * releasesPerFolder;
        }

        /**
         * Requirements in the whole run: {@code requirements × (1 + f + f² + … + f^(depth-1))}.
         * Saturates at {@link Long#MAX_VALUE} rather than wrapping, so an absurd plan is refused as
         * too big instead of passing as small. Negative inputs count as zero; the gate refuses them.
         */
        public long requirementsTotal() {
            long perTree = 0;
            long level = 1;
            int depth = Math.max(1, requirementDepth);
            long fanout = Math.max(0, requirementFanout);
            for (int i = 0; i < depth; i++) {
                perTree = saturatingAdd(perTree, level);
                level = saturatingMultiply(level, fanout);
            }
            return saturatingMultiply(Math.max(0, requirements), perTree);
        }

        /** Requirements in the deepest level only — the ones coverage may land on. */
        public long requirementLeaves() {
            long leaves = Math.max(0, requirements);
            for (int i = 1; i < Math.max(1, requirementDepth); i++) {
                leaves = saturatingMultiply(leaves, Math.max(0, requirementFanout));
            }
            return leaves;
        }

        private static long saturatingAdd(long a, long b) {
            long r = a + b;
            return r < 0 ? Long.MAX_VALUE : r;
        }

        private static long saturatingMultiply(long a, long b) {
            if (a == 0 || b == 0) {
                return 0;
            }
            return a > Long.MAX_VALUE / b ? Long.MAX_VALUE : a * b;
        }
    }

    /**
     * @param coveragePerRequirement probability, in [0,1], that a coverable requirement is covered by
     *                               at least one test. A covered requirement is linked to between 1
     *                               and {@link PlanResolver#MAX_TESTS_PER_COVERED_REQUIREMENT} distinct
     *                               tests. Spec §7's default band is 0.6–0.8
     * @param tracesPerRequirement   probability, in [0,1], that a requirement traces to at least one
     *                               later requirement — between 1 and
     *                               {@link PlanResolver#MAX_TRACES_PER_REQUIREMENT}, always from a
     *                               lower key to a higher one
     * @param stepParameterDensity   probability, in [0,1], that a (test-parameter, design step) pair
     *                               of the same test gets a step-parameter recording a value. At most
     *                               one per pair: ALM stores a duplicate (probe 44)
     * @param defectLinkDensity      probability, in [0,1], that a defect is linked to between 1 and
     *                               {@link PlanResolver#MAX_LINKS_PER_DEFECT} records of this run
     *                               (requirements, tests, other defects). A defect pair is unordered:
     *                               ALM refuses B-to-A after A-to-B (probe 44)
     */
    public record Density(double coveragePerRequirement, double tracesPerRequirement,
                          double stepParameterDensity, double defectLinkDensity) {

        /** S6's density: no step-parameters, no defect links. */
        public Density(double coveragePerRequirement, double tracesPerRequirement) {
            this(coveragePerRequirement, tracesPerRequirement, 0, 0);
        }

        /** S2's density: coverage only. */
        public Density(double coveragePerRequirement) {
            this(coveragePerRequirement, 0);
        }
    }

    /**
     * @param testSubtypeId   the {@code subtype-id} every generated test carries. Default
     *                        {@code MANUAL} (probe 4's verified create body). Validated against the
     *                        project's test subtypes when ALM lists any (probe 42: the sandbox lists
     *                        18), and recorded as unverified when it lists none
     * @param dateAnchor      the "today" every generated date is relative to. Null until a preview
     *                        stamps it — the resolver is pure and reads no clock — and from then on
     *                        part of the digest, so a run executed after midnight is still the run
     *                        that was previewed
     * @param containerTypeId the requirement {@code type-id} of every internal (non-leaf) node of a
     *                        requirement tree. Null means the first subtype by id with
     *                        {@code has-direct-coverage=N}. Must be one of the project's subtypes;
     *                        probe 43 found every subtype may hold children
     * @param defectLookupFields the defect LookupList fields to fill, each with a value drawn from its
     *                        own list. Null or empty means {@link #DEFAULT_DEFECT_LOOKUPS}. The
     *                        project's <em>required</em> lookup fields are filled whether listed or
     *                        not (probe 44: {@code severity} is required on the sandbox). A field
     *                        that is not a LookupList with a non-empty list is a preview problem,
     *                        never an invented value
     * @param richText        P5: formatted memos and parameter tokens
     * @param attachedImages  P6: with {@code richText}, a defect's picture is an ATTACHMENT its description points
     *                        at ({@link GenEntity#MEMO_IMAGE}) rather than an inline {@code data:} PNG. Off by
     *                        default, so a plan that does not ask resolves to exactly the nodes - and digest - it did
     */
    public record Options(String testSubtypeId, LocalDate dateAnchor, String containerTypeId,
                          java.util.List<String> defectLookupFields, boolean richText,
                          boolean attachedImages) {

        public static final String DEFAULT_TEST_SUBTYPE = "MANUAL";
        /**
         * Stock ALM's two defect classification lists. {@code status} is absent on purpose: a
         * non-New status is UNVERIFIED.
         */
        public static final java.util.List<String> DEFAULT_DEFECT_LOOKUPS = java.util.List.of("severity", "priority");

        public Options {
            testSubtypeId = testSubtypeId == null || testSubtypeId.isBlank()
                    ? DEFAULT_TEST_SUBTYPE
                    : testSubtypeId;
            containerTypeId = containerTypeId == null || containerTypeId.isBlank() ? null : containerTypeId;
            defectLookupFields = defectLookupFields == null || defectLookupFields.isEmpty()
                    ? DEFAULT_DEFECT_LOOKUPS
                    : defectLookupFields.stream().map(f -> f == null ? "" : f.strip()).distinct().toList();
        }

        /** P5's options: inline pictures. */
        public Options(String testSubtypeId, LocalDate dateAnchor, String containerTypeId,
                       java.util.List<String> defectLookupFields, boolean richText) {
            this(testSubtypeId, dateAnchor, containerTypeId, defectLookupFields, richText, false);
        }

        /** S7's options: plain memo text. */
        public Options(String testSubtypeId, LocalDate dateAnchor, String containerTypeId,
                       java.util.List<String> defectLookupFields) {
            this(testSubtypeId, dateAnchor, containerTypeId, defectLookupFields, false, false);
        }

        /** S6's options: the default defect lookups. */
        public Options(String testSubtypeId, LocalDate dateAnchor, String containerTypeId) {
            this(testSubtypeId, dateAnchor, containerTypeId, null);
        }

        /** S2's options: no container subtype. */
        public Options(String testSubtypeId, LocalDate dateAnchor) {
            this(testSubtypeId, dateAnchor, null);
        }

        public static Options defaults() {
            return new Options(DEFAULT_TEST_SUBTYPE, null, null);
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

    /**
     * This plan with its date anchor stamped — done once, by whoever renders the preview.
     *
     * <p>⚠️ Every option is carried across, through the canonical constructor: the P5 live run found this method
     * using a shorter one, which silently reset {@code richText} to false on every preview.
     */
    public GenerationPlan withDateAnchor(LocalDate anchor) {
        return new GenerationPlan(domain, project, seed, counts, density,
                new Options(options.testSubtypeId(), anchor, options.containerTypeId(),
                        options.defectLookupFields(), options.richText(), options.attachedImages()));
    }
}
