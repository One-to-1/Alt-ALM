package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.generator.DryRunPreview;
import ai.surgeone.altalm.bff.generator.GeneratorService;
import ai.surgeone.altalm.bff.generator.Refusal;
import ai.surgeone.altalm.bff.generator.cleanup.CleanupPreview;
import ai.surgeone.altalm.bff.generator.cleanup.CleanupResult;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.run.RunProgress;
import ai.surgeone.altalm.bff.generator.run.Throughput;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * The generator API's wire shapes ({@code /api/generator}).
 *
 * <p>Explicit records rather than the engine's own types, for two reasons that are both about values
 * surviving a round trip through a browser:
 * <ul>
 *   <li>⚠️ <strong>The seed travels as a string.</strong> It is a 64-bit integer; a JavaScript number
 *       holds 53 bits, so a seed echoed back as a number comes back rounded — a different run, which
 *       the digest check then refuses as PLAN_CHANGED with no hint why.</li>
 *   <li>The date anchor travels as an ISO date string, not whatever the JSON mapper's default for
 *       {@link LocalDate} happens to be.</li>
 * </ul>
 *
 * <p>The target project is named in full in {@link Target} — the operator must see which project a
 * run will write into (user, 2026-11-30). That is the same disclosure {@code GET /api/projects}
 * already makes to the browser; logs keep using the pseudonym.
 */
public final class GeneratorDto {

    private GeneratorDto() {
    }

    /** The project a request is about — named in full, so nobody runs a plan against the wrong one. */
    public record Target(String domain, String project, String pseudonym, boolean sandbox) {
        static Target of(AlmProjectRef p, boolean sandbox) {
            return new Target(p.domain(), p.project(), p.pseudonym(), sandbox);
        }
    }

    /** A refusal, by code: callers branch on {@code code}, never on {@code detail}. */
    public record RefusalDto(String code, String detail) {
        static RefusalDto of(Refusal r) {
            return r == null ? null : new RefusalDto(r.code().name(), r.detail());
        }
    }

    public record ConfigResponse(Target target, boolean plannable, boolean executable, RefusalDto refusal,
                                 String prefix, int maxRowsPerRun) {
    }

    /**
     * {@link GenerationPlan}'s options, with the date anchor as {@code yyyy-MM-dd}.
     *
     * @param containerTypeId the requirement subtype of a tree's internal nodes; null for the default
     */
    public record OptionsDto(String testSubtypeId, String dateAnchor, String containerTypeId,
                             java.util.List<String> defectLookupFields, Boolean richText,
                             Boolean attachedImages) {

        /** P5's form: no attached pictures. */
        public OptionsDto(String testSubtypeId, String dateAnchor, String containerTypeId,
                          java.util.List<String> defectLookupFields, Boolean richText) {
            this(testSubtypeId, dateAnchor, containerTypeId, defectLookupFields, richText, null);
        }

        public OptionsDto(String testSubtypeId, String dateAnchor, String containerTypeId,
                          java.util.List<String> defectLookupFields) {
            this(testSubtypeId, dateAnchor, containerTypeId, defectLookupFields, null);
        }


        /** The pre-S7 form: default defect lookups. */
        public OptionsDto(String testSubtypeId, String dateAnchor, String containerTypeId) {
            this(testSubtypeId, dateAnchor, containerTypeId, null);
        }
    }

    /**
     * {@link GenerationPlan.Counts} on the wire. ⚠️ Boxed on purpose: Jackson 3 refuses a missing
     * member for a primitive ({@code FAIL_ON_NULL_FOR_PRIMITIVES}), so a client written before S6
     * added the release and tree counts would get a 400 for a plan that was valid yesterday. Absent
     * means what an S2 plan meant: flat requirements (depth 1), nothing else.
     */
    public record CountsDto(Integer testFolders, Integer testsPerFolder, Integer requirements,
                            Integer requirementDepth, Integer requirementFanout, Integer releaseFolders,
                            Integer releasesPerFolder, Integer cyclesPerRelease, Integer milestonesPerRelease,
                            Integer designStepsPerTest, Integer parametersPerTest, Integer defects,
                            Integer testSetFolders, Integer testSetsPerFolder, Integer instancesPerSet,
                            Integer runsPerInstance) {

        static CountsDto of(GenerationPlan.Counts c) {
            return new CountsDto(c.testFolders(), c.testsPerFolder(), c.requirements(), c.requirementDepth(),
                    c.requirementFanout(), c.releaseFolders(), c.releasesPerFolder(), c.cyclesPerRelease(),
                    c.milestonesPerRelease(), c.designStepsPerTest(), c.parametersPerTest(), c.defects(),
                    c.testSetFolders(), c.testSetsPerFolder(), c.instancesPerSet(), c.runsPerInstance());
        }

        GenerationPlan.Counts toCounts() {
            return new GenerationPlan.Counts(or0(testFolders), or0(testsPerFolder), or0(requirements),
                    requirementDepth == null ? 1 : requirementDepth, or0(requirementFanout),
                    or0(releaseFolders), or0(releasesPerFolder), or0(cyclesPerRelease),
                    or0(milestonesPerRelease), or0(designStepsPerTest), or0(parametersPerTest), or0(defects),
                    or0(testSetFolders), or0(testSetsPerFolder), or0(instancesPerSet), or0(runsPerInstance));
        }

        private static int or0(Integer v) {
            return v == null ? 0 : v;
        }
    }

    /** {@link GenerationPlan.Density} on the wire; boxed for the same reason as {@link CountsDto}. */
    public record DensityDto(Double coveragePerRequirement, Double tracesPerRequirement,
                             Double stepParameterDensity, Double defectLinkDensity) {

        static DensityDto of(GenerationPlan.Density d) {
            return new DensityDto(d.coveragePerRequirement(), d.tracesPerRequirement(),
                    d.stepParameterDensity(), d.defectLinkDensity());
        }

        GenerationPlan.Density toDensity() {
            return new GenerationPlan.Density(or0(coveragePerRequirement), or0(tracesPerRequirement),
                    or0(stepParameterDensity), or0(defectLinkDensity));
        }

        private static double or0(Double v) {
            return v == null ? 0 : v;
        }
    }

    /**
     * {@link GenerationPlan} on the wire.
     *
     * @param seed decimal string, or null/blank for "assign one"
     */
    public record PlanDto(String domain, String project, String seed, CountsDto counts,
                          DensityDto density, OptionsDto options) {

        static PlanDto of(GenerationPlan p) {
            return new PlanDto(p.domain(), p.project(), p.seed() == null ? null : Long.toString(p.seed()),
                    CountsDto.of(p.counts()), DensityDto.of(p.density()), new OptionsDto(p.options().testSubtypeId(),
                    p.options().dateAnchor() == null ? null : p.options().dateAnchor().toString(),
                    p.options().containerTypeId(), p.options().defectLookupFields(), p.options().richText(),
                    p.options().attachedImages()));
        }

        GenerationPlan toPlan() {
            Long s;
            try {
                s = seed == null || seed.isBlank() ? null : Long.parseLong(seed.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("seed must be a decimal 64-bit integer, as a string");
            }
            LocalDate anchor;
            try {
                anchor = options == null || options.dateAnchor() == null || options.dateAnchor().isBlank()
                        ? null : LocalDate.parse(options.dateAnchor().trim());
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("options.dateAnchor must be yyyy-MM-dd");
            }
            return new GenerationPlan(domain, project, s, counts == null ? null : counts.toCounts(),
                    density == null ? null : density.toDensity(),
                    new GenerationPlan.Options(options == null ? null : options.testSubtypeId(), anchor,
                            options == null ? null : options.containerTypeId(),
                            options == null ? null : options.defectLookupFields(),
                            options != null && Boolean.TRUE.equals(options.richText()),
                            options != null && Boolean.TRUE.equals(options.attachedImages())));
        }
    }

    /**
     * A dry run.
     *
     * @param plan the plan as stamped — send it back unchanged, with {@code preview.runId} and
     *             {@code preview.digest}, to start the run
     */
    public record PreviewResponse(Target target, PlanDto plan, DryRunPreview preview) {
    }

    public record StartRequest(PlanDto plan, String runId, String previewedDigest) {
    }

    /** A run was queued; poll {@code GET /api/generator/runs/{runId}}. */
    public record Accepted(String runId) {
    }

    public record HaltDto(String key, String kind, String errorId, String detail) {
    }

    public record ProgressResponse(String runId, String state, int done, int total, String currentKey,
                                   HaltDto halt, Map<String, String> ids, Throughput throughput) {
        static ProgressResponse of(RunProgress p) {
            return new ProgressResponse(p.runId(), p.state().name(), p.done(), p.total(), p.currentKey(),
                    p.halt().map(h -> new HaltDto(h.key(), h.kind() == null ? null : h.kind().name(),
                            h.errorId(), h.detail())).orElse(null),
                    p.ids(), p.throughput());
        }
    }

    /**
     * @param mode            {@code REPLAY} (from the run's manifest) or {@code SWEEP} (by its name
     *                        prefix, when the manifest is lost)
     * @param execute         false or absent previews; true deletes
     * @param previewedDigest the digest of the cleanup preview the operator approved; required to
     *                        execute
     */
    public record CleanupRequest(String mode, Boolean execute, String previewedDigest) {

        boolean executes() {
            return Boolean.TRUE.equals(execute);
        }

        GeneratorService.CleanupMode parsedMode() {
            if (mode == null) {
                throw new IllegalArgumentException("mode must be REPLAY or SWEEP");
            }
            try {
                return GeneratorService.CleanupMode.valueOf(mode.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("mode must be REPLAY or SWEEP");
            }
        }
    }

    public record CleanupItemDto(String collection, String id, String label, boolean present) {
    }

    public record CleanupResultDto(int planned, int deleted, int alreadyAbsent, String stoppedAt,
                                   List<String> refused, boolean complete) {
        static CleanupResultDto of(CleanupResult r) {
            return r == null ? null : new CleanupResultDto(r.planned(), r.deleted(), r.alreadyAbsent(),
                    r.stoppedAt().orElse(null), r.refused(), r.complete());
        }
    }

    /**
     * A cleanup preview, and its result when it was executed.
     *
     * @param refused rows the query matched that are not provably this run's — never deleted
     * @param digest  echo it as {@code previewedDigest} to execute exactly this preview
     */
    public record CleanupResponse(Target target, String runId, String source, List<CleanupItemDto> items,
                                  List<String> refused, long toDelete, String digest,
                                  CleanupResultDto result) {
        static CleanupResponse of(Target target, CleanupPreview p, CleanupResult result) {
            return new CleanupResponse(target, p.runId(), p.source().name(),
                    p.items().stream().map(i -> new CleanupItemDto(i.collection(), i.id(), i.label(),
                            i.present())).toList(),
                    p.refused(), p.toDelete(), p.digest(), CleanupResultDto.of(result));
        }
    }
}
