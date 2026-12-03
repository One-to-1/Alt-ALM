package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** P5: the generator's rich-text option - formatted memos, and parameter tokens that bind (probe 53). */
class RichTextPlanTest {

    private static final LocalDate ANCHOR = LocalDate.of(2026, 1, 1);
    private final PlanResolver resolver = new PlanResolver("ALTALM-GEN");
    private final ProjectContext ctx = GeneratorFixtures.sandboxContext();

    private ResolvedRun resolve(boolean rich) {
        // 2 tests x (2 steps, 2 parameters), 2 defects
        GenerationPlan.Counts counts = new GenerationPlan.Counts(1, 2, 0, 1, 0, 0, 0, 0, 0, 2, 2, 2);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", 11L, counts, new GenerationPlan.Density(0),
                new GenerationPlan.Options("MANUAL", ANCHOR, null, null, rich));
        return resolver.resolve(plan, ctx, "000000", 11L);
    }

    private static String text(GenNode n, String field) {
        return ((FieldValue.Literal) n.single(field)).value();
    }

    @Test
    @DisplayName("off: exactly the plain plan - same nodes, same digest")
    void offIsPlain() {
        GenerationPlan.Counts counts = new GenerationPlan.Counts(1, 2, 0, 1, 0, 0, 0, 0, 0, 2, 2, 2);
        GenerationPlan plain = new GenerationPlan("DOM", "SANDBOX", 11L, counts, new GenerationPlan.Density(0),
                new GenerationPlan.Options("MANUAL", ANCHOR));
        assertThat(resolve(false).digest()).isEqualTo(resolver.resolve(plain, ctx, "000000", 11L).digest());
        assertThat(resolve(true).digest()).isNotEqualTo(resolve(false).digest());
    }

    @Test
    @DisplayName("probe 53: with tokens, every parameter is created BEFORE any step that names it")
    void parametersFirst() {
        List<GenNode> nodes = resolve(true).nodes();
        int lastParam = -1;
        int firstStep = Integer.MAX_VALUE;
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i).entity() == GenEntity.TEST_PARAMETER) {
                lastParam = i;
            }
            if (nodes.get(i).entity() == GenEntity.DESIGN_STEP) {
                firstStep = Math.min(firstStep, i);
            }
        }
        assertThat(lastParam).isLessThan(firstStep);
    }

    @Test
    @DisplayName("each step names its OWN test's parameters, entity-encoded, and is formatted")
    void stepsCarryTheirTestsTokens() {
        List<GenNode> nodes = resolve(true).nodes();
        for (GenNode step : nodes.stream().filter(n -> n.entity() == GenEntity.DESIGN_STEP).toList()) {
            String test = step.dependsOn().getFirst();
            List<String> ownParams = nodes.stream()
                    .filter(n -> n.entity() == GenEntity.TEST_PARAMETER && n.dependsOn().getFirst().equals(test))
                    .map(n -> text(n, "name")).toList();
            List<String> otherParams = nodes.stream()
                    .filter(n -> n.entity() == GenEntity.TEST_PARAMETER && !n.dependsOn().getFirst().equals(test))
                    .map(n -> text(n, "name")).toList();
            String d = text(step, "description");
            assertThat(ownParams).hasSize(2).allSatisfy(p -> assertThat(d).contains(HtmlText.token(p)));
            assertThat(otherParams).allSatisfy(p -> assertThat(d).doesNotContain(p));
            assertThat(d).startsWith("<html><body>").containsPattern("<(b|i|u)>").doesNotContain("<<<");
        }
    }

    @Test
    @DisplayName("defects get the symptom, numbered steps to reproduce, and an environment table")
    void richDefects() {
        resolve(true).nodes().stream().filter(n -> n.entity() == GenEntity.DEFECT).forEach(d ->
                assertThat(text(d, "description")).contains("<ol><li>").contains("<table").contains("Steps to reproduce")
                        .contains("<img src=\"data:image/png;base64,iVBORw0KGgo"));
    }

    private ResolvedRun resolveAttached() {
        GenerationPlan.Counts counts = new GenerationPlan.Counts(1, 2, 0, 1, 0, 0, 0, 0, 0, 2, 2, 2);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", 11L, counts, new GenerationPlan.Density(0),
                new GenerationPlan.Options("MANUAL", ANCHOR, null, null, true, true));
        return resolver.resolve(plan, ctx, "000000", 11L);
    }

    @Test
    @DisplayName("P6 attached pictures: each defect is followed by its MEMO_IMAGE row, the defect created without one")
    void attachedImages() {
        List<GenNode> nodes = resolveAttached().nodes();
        List<GenNode> defects = nodes.stream().filter(n -> n.entity() == GenEntity.DEFECT).toList();
        List<GenNode> images = nodes.stream().filter(n -> n.entity() == GenEntity.MEMO_IMAGE).toList();
        assertThat(images).hasSameSizeAs(defects).isNotEmpty();
        for (GenNode d : defects) {
            assertThat(text(d, "description")).contains("<table").doesNotContain("<img");
            GenNode img = nodes.get(nodes.indexOf(d) + 1);
            assertThat(img.entity()).isEqualTo(GenEntity.MEMO_IMAGE);
            assertThat(img.dependsOn()).containsExactly(d.key());
            assertThat(text(img, "name")).isEqualTo(text(d, "name") + "-chart.png");
            // The description it puts back is the defect's own, plus the picture whose address fills the slot.
            assertThat(text(img, "description")).startsWith(text(d, "description").replace("</body></html>", ""))
                    .contains("<img src=\"" + HtmlText.IMAGE_SLOT + "\"").doesNotContain("data:image");
            assertThat(InlineImage.png(Long.parseLong(text(img, "seed"))))
                    .startsWith((byte) 0x89, (byte) 'P', (byte) 'N', (byte) 'G');
        }
        // Deterministic, and a different plan from inline - the inline one's digest is untouched (offIsPlain).
        assertThat(resolveAttached().digest()).isEqualTo(resolveAttached().digest())
                .isNotEqualTo(resolve(true).digest());
    }

    @Test
    @DisplayName("a generated picture is a real PNG, the same for the same seed, different for another")
    void inlineImageDeterministic() {
        String a = InlineImage.barChart(new SplitMix64(5));
        assertThat(a).isEqualTo(InlineImage.barChart(new SplitMix64(5))).isNotEqualTo(InlineImage.barChart(new SplitMix64(6)));
        byte[] png = java.util.Base64.getDecoder().decode(a.substring("data:image/png;base64,".length()));
        assertThat(png).startsWith((byte) 0x89, (byte) 'P', (byte) 'N', (byte) 'G');
        assertThat(png.length).isLessThan(4000);
    }

    @Test
    @DisplayName("the plain sentences are the same with rich text on or off - decoration has its own stream")
    void sameWords() {
        List<GenNode> off = resolve(false).nodes().stream().filter(n -> n.entity() == GenEntity.DESIGN_STEP).toList();
        List<GenNode> on = resolve(true).nodes().stream().filter(n -> n.entity() == GenEntity.DESIGN_STEP).toList();
        for (int i = 0; i < off.size(); i++) {
            String plain = text(off.get(i), "description").replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
            assertThat(text(on.get(i), "description").replaceAll("<[^>]+>", " ").replaceAll("\\s+", " "))
                    .contains(plain);
        }
    }

    @Test
    @DisplayName("live-run regression: stamping the date anchor keeps every option, rich text included")
    void dateAnchorKeepsOptions() {
        GenerationPlan.Options o = new GenerationPlan.Options("MANUAL", null, "3", List.of("severity"), true);
        GenerationPlan stamped = new GenerationPlan("DOM", "SANDBOX", 1L,
                new GenerationPlan.Counts(1, 1, 0), new GenerationPlan.Density(0), o).withDateAnchor(ANCHOR);
        assertThat(stamped.options()).isEqualTo(new GenerationPlan.Options("MANUAL", ANCHOR, "3", List.of("severity"), true));
    }

    @Test
    @DisplayName("HtmlText's rich builders encode everything they did not write as markup")
    void buildersEncode() {
        SplitMix64 r = new SplitMix64(1);
        assertThat(HtmlText.token("a<b>")).isEqualTo("&lt;&lt;&lt;a&lt;b&gt;&gt;&gt;&gt;");
        assertThat(HtmlText.emphasised("if x < y then <script> runs now", r)).doesNotContain("<script>").contains("&lt;script&gt;");
        assertThat(HtmlText.list(false, List.of("<i>"))).isEqualTo("<ul><li>&lt;i&gt;</li></ul>");
        assertThat(HtmlText.table(List.of(List.of("a&b")))).contains("<td>a&amp;b</td>");
    }
}
