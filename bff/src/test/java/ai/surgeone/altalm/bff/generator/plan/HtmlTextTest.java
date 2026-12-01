package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Memo text the generator writes: HTML only (probe 27), and never a parameter token (probe 9). */
class HtmlTextTest {

    @Test
    @DisplayName("a <<<token>>> is entity-encoded, so a design step cannot register a parameter by accident")
    void tokenEncoded() {
        assertThat(HtmlText.paragraph("use <<<x>>> here"))
                .contains("&lt;&lt;&lt;x&gt;&gt;&gt;")
                .doesNotContain("<<<");
    }

    @Test
    @DisplayName("always a full <html><body> document, one <p> per paragraph, no newline")
    void shape() {
        String html = HtmlText.paragraphs(List.of("a & b", "line\nbreak \"q\""));
        assertThat(html).isEqualTo("<html><body><p>a &amp; b</p><p>line break &quot;q&quot;</p></body></html>");
        assertThat(html).doesNotContain("\n").startsWith("<html><body>");
    }

    @Test
    @DisplayName("a generated design step passes the real validator against the captured metadata")
    void designStepValidates() {
        ProjectContext ctx = GeneratorFixtures.sandboxContext();
        AlmWriteValidator validator = GeneratorFixtures.validator(ctx);
        SplitMix64 r = new SplitMix64(7);
        Map<String, List<String>> body = new LinkedHashMap<>();
        body.put("name", List.of("ALTALM-GEN-000000-STEP-001"));
        body.put("parent-id", List.of("1"));
        body.put("description", List.of(HtmlText.paragraphs(TextCorpus.sentences(r, 1, 2, TextCorpus::action))));
        body.put("expected", List.of(HtmlText.paragraph(TextCorpus.expectation(r))));
        assertThat(validator.validate(ctx.project(), "design-step", body)).isEmpty();
    }
}
