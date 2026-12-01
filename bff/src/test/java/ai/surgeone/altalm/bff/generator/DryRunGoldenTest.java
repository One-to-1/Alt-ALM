package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import ai.surgeone.altalm.bff.generator.plan.CanonicalJson;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.PlanResolver;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The whole dry run — resolve, validate, render — pinned byte for byte.
 *
 * <p>If this fails, the rows a run would write have changed. That may be intended (a new field, a
 * new entity); then regenerate with {@code ./mvnw test -Dtest=DryRunGoldenTest
 * -Dgenerator.golden.update=true} and <strong>read the diff</strong> before committing it — the diff
 * is the review. It must never be regenerated just to make the build green.
 *
 * <p>Inputs are fully offline: the masked context fixture (no real domain, project, host or user)
 * and the real {@link AlmWriteValidator} over the repo's captured field metadata.
 */
class DryRunGoldenTest {

    private static final Path GOLDEN = Path.of("src", "test", "resources", "generator", "golden-s2.json");
    private static final Path GOLDEN_S6 = Path.of("src", "test", "resources", "generator", "golden-s6.json");
    private static final Path GOLDEN_S7 = Path.of("src", "test", "resources", "generator", "golden-s7.json");
    private static final LocalDate ANCHOR = LocalDate.of(2026, 1, 1);

    private static GenerationPlan plan(long seed, String subtype) {
        return GeneratorFixtures.plan(seed, 2, 2, 4, 0.75, subtype, ANCHOR);
    }

    private static Map<String, Object> dryRun(long seed, String subtype) {
        ProjectContext ctx = GeneratorFixtures.sandboxContext();
        ResolvedRun run = new PlanResolver("ALTALM-GEN").resolve(plan(seed, subtype), ctx, "000000", seed);
        DryRunPreview preview = new PreviewRenderer().render(run, ctx, GeneratorFixtures.validator(ctx));
        Map<String, Object> both = new LinkedHashMap<>();
        both.put("preview", preview.toCanonical());
        both.put("run", CanonicalJson.run(run));
        return both;
    }

    @Test
    @DisplayName("seed 42, run 000000: byte-equal to golden-s2.json")
    void golden() throws IOException {
        String actual = CanonicalJson.write(dryRun(42, "MANUAL"));
        if (Boolean.getBoolean("generator.golden.update")) {
            Files.writeString(GOLDEN, actual, StandardCharsets.UTF_8);
        }
        // \r stripped only to survive a checkout that ignored .gitattributes (eol=lf); the
        // canonical form itself never emits one.
        String expected = Files.readString(GOLDEN, StandardCharsets.UTF_8).replace("\r", "");
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    @DisplayName("the golden run has no problems: every body passes the real validator")
    void goldenIsClean() {
        assertThat(CanonicalJson.write(dryRun(42, "MANUAL"))).contains("\"problems\": []");
        ProjectContext ctx = GeneratorFixtures.sandboxContext();
        ResolvedRun run = new PlanResolver("ALTALM-GEN").resolve(plan(42, "MANUAL"), ctx, "000000", 42);
        DryRunPreview preview = new PreviewRenderer().render(run, ctx, GeneratorFixtures.validator(ctx));
        assertThat(preview.problems()).isEmpty();
        // api-ref 6.1: the requirement sample is in the order the write sends it.
        assertThat(preview.samples().get("requirements")).extracting(DryRunPreview.SampleField::field)
                .containsExactly("name", "parent-id", "type-id");
        assertThat(preview.samples().get("requirements").get(1).values()).containsExactly("<root:0>");
        assertThat(preview.samples().get("tests").get(1).values()).containsExactly("<TFLD-001>");
        assertThat(preview.digest()).isEqualTo(run.digest());
    }

    @Test
    @DisplayName("seed 43 resolves to a different run")
    void otherSeedDiffers() {
        assertThat(CanonicalJson.write(dryRun(43, "MANUAL"))).isNotEqualTo(CanonicalJson.write(dryRun(42, "MANUAL")));
    }

    @Test
    @DisplayName("an unknown subtype, when the project lists subtypes, shows in problems and does not throw")
    void badOptionIsAProblem() {
        ProjectContext ctx = GeneratorFixtures.sandboxContext();
        ResolvedRun run = new PlanResolver("ALTALM-GEN").resolve(plan(42, "NO-SUCH-TYPE"), ctx, "000000", 42);
        DryRunPreview preview = new PreviewRenderer().render(run, ctx, GeneratorFixtures.validator(ctx));
        assertThat(preview.problems()).anySatisfy(p -> {
            assertThat(p.code()).isEqualTo("unknown-subtype");
            assertThat(p.field()).isEqualTo("options.testSubtypeId");
        });
    }

    @Test
    @DisplayName("the golden file carries no real project identity")
    void goldenIsMasked() throws IOException {
        String golden = Files.readString(GOLDEN, StandardCharsets.UTF_8);
        assertThat(golden).doesNotContain("qcbin").doesNotContain("http");
    }

    /**
     * S6's contract-run shape: 1 release folder × 2 releases × 2 cycles × 1 milestone, a depth-3,
     * fanout-2 requirement tree, trace density 0.3.
     */
    private static GenerationPlan s6Plan() {
        return new GenerationPlan("DOM", "SANDBOX", 42L,
                new GenerationPlan.Counts(1, 2, 2, 3, 2, 1, 2, 2, 1),
                new GenerationPlan.Density(0.7, 0.3),
                new GenerationPlan.Options("MANUAL", ANCHOR));
    }

    @Test
    @DisplayName("S6 seed 42, run 000000: byte-equal to golden-s6.json, and clean")
    void goldenS6() throws IOException {
        ProjectContext ctx = GeneratorFixtures.sandboxContext();
        ResolvedRun run = new PlanResolver("ALTALM-GEN").resolve(s6Plan(), ctx, "000000", 42);
        DryRunPreview preview = new PreviewRenderer().render(run, ctx, GeneratorFixtures.validator(ctx));
        Map<String, Object> both = new LinkedHashMap<>();
        both.put("preview", preview.toCanonical());
        both.put("run", CanonicalJson.run(run));
        String actual = CanonicalJson.write(both);
        if (Boolean.getBoolean("generator.golden.update")) {
            Files.writeString(GOLDEN_S6, actual, StandardCharsets.UTF_8);
        }
        assertThat(actual).isEqualTo(Files.readString(GOLDEN_S6, StandardCharsets.UTF_8).replace(String.valueOf((char) 13), ""));
        assertThat(preview.problems()).isEmpty();
        // The order probe 43 sent and committed: name, parent-id, start-date, end-date.
        assertThat(preview.samples().get("release-cycles")).extracting(DryRunPreview.SampleField::field)
                .containsExactly("name", "parent-id", "start-date", "end-date");
        assertThat(preview.samples().get("milestones").get(1).values()).containsExactly("<REL-001>");
        assertThat(run.counts()).containsEntry("release-folders", 1).containsEntry("releases", 2)
                .containsEntry("release-cycles", 4).containsEntry("milestones", 2)
                .containsEntry("requirements", 14);
        assertThat(run.counts().get("req-traces")).isPositive();
    }

    /**
     * S7's contract-run shape: 1 folder × 2 tests × 3 steps × 2 parameters, step-parameter density
     * 0.5, 2 requirements, 4 defects, defect-link density 0.5.
     */
    private static GenerationPlan s7Plan() {
        return new GenerationPlan("DOM", "SANDBOX", 42L,
                new GenerationPlan.Counts(1, 2, 2, 1, 0, 0, 0, 0, 0, 3, 2, 4),
                new GenerationPlan.Density(0.5, 0, 0.5, 0.5),
                new GenerationPlan.Options("MANUAL", ANCHOR));
    }

    @Test
    @DisplayName("S7 seed 42, run 000000: byte-equal to golden-s7.json, and clean")
    void goldenS7() throws IOException {
        ProjectContext ctx = GeneratorFixtures.sandboxContext();
        ResolvedRun run = new PlanResolver("ALTALM-GEN").resolve(s7Plan(), ctx, "000000", 42);
        DryRunPreview preview = new PreviewRenderer().render(run, ctx, GeneratorFixtures.validator(ctx));
        Map<String, Object> both = new LinkedHashMap<>();
        both.put("preview", preview.toCanonical());
        both.put("run", CanonicalJson.run(run));
        String actual = CanonicalJson.write(both);
        if (Boolean.getBoolean("generator.golden.update")) {
            Files.writeString(GOLDEN_S7, actual, StandardCharsets.UTF_8);
        }
        assertThat(actual).isEqualTo(Files.readString(GOLDEN_S7, StandardCharsets.UTF_8).replace(String.valueOf((char) 13), ""));
        assertThat(preview.problems()).isEmpty();
        // Probe 44's committed orders.
        assertThat(preview.samples().get("step-parameters")).extracting(DryRunPreview.SampleField::field)
                .containsExactly("used-by-owner-id", "parent-id", "used-by-owner-type", "actual-value");
        assertThat(preview.samples().get("defects")).extracting(DryRunPreview.SampleField::field)
                .startsWith("name", "detected-by", "creation-time", "severity");
        assertThat(preview.samples().get("defect-links")).extracting(DryRunPreview.SampleField::field)
                .containsExactly("first-endpoint-id", "second-endpoint-id", "second-endpoint-type");
        assertThat(run.counts()).containsEntry("design-steps", 6).containsEntry("test-parameters", 4)
                .containsEntry("defects", 4);
        assertThat(run.counts().get("step-parameters")).isPositive();
        assertThat(run.counts().get("defect-links")).isPositive();
    }
}
