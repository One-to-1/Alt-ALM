package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The resolver's behaviour on specific inputs. The properties that must hold for <em>every</em>
 * seed live in {@link PlanInvariantsTest}; the exact bytes live in the golden file.
 */
class PlanResolverTest {

    private static final LocalDate ANCHOR = LocalDate.of(2026, 1, 1);
    private final PlanResolver resolver = new PlanResolver("ALTALM-GEN");
    private final ProjectContext ctx = GeneratorFixtures.sandboxContext();

    private ResolvedRun resolve(int folders, int perFolder, int reqs, double density) {
        return resolver.resolve(GeneratorFixtures.plan(42L, folders, perFolder, reqs, density, "MANUAL", ANCHOR),
                ctx, "000000", 42L);
    }

    private static List<GenNode> of(ResolvedRun run, GenEntity e) {
        return run.nodes().stream().filter(n -> n.entity() == e).toList();
    }

    @Test
    @DisplayName("the skeleton: folders under the root, tests in folders, requirements under root 0, coverage between")
    void skeleton() {
        ResolvedRun run = resolve(2, 3, 4, 1.0);

        assertThat(run.counts()).containsEntry("test-folders", 2).containsEntry("tests", 6)
                .containsEntry("requirements", 4);
        assertThat(run.counts().get("requirement-coverages")).isBetween(4, 12);

        GenNode folder = of(run, GenEntity.TEST_FOLDER).getFirst();
        assertThat(folder.key()).isEqualTo("TFLD-001");
        assertThat(folder.fields().keySet()).containsExactly("name", "parent-id");
        assertThat(folder.single("name")).isEqualTo(new FieldValue.Literal("ALTALM-GEN-000000-TFLD-001"));
        assertThat(folder.single("parent-id")).isEqualTo(new FieldValue.Root("test-folders"));

        GenNode test = of(run, GenEntity.TEST).get(3);
        assertThat(test.key()).isEqualTo("TEST-004");
        assertThat(test.fields().keySet()).containsExactly("name", "parent-id", "subtype-id");
        assertThat(test.single("parent-id")).isEqualTo(new FieldValue.Ref("TFLD-002"));
        assertThat(test.dependsOn()).containsExactly("TFLD-002");
        assertThat(test.single("subtype-id")).isEqualTo(new FieldValue.Literal("MANUAL"));

        GenNode req = of(run, GenEntity.REQUIREMENT).getFirst();
        // api-ref 6.1 / probe 4: a requirement commits only as name, parent-id, type-id.
        assertThat(req.fields().keySet()).containsExactly("name", "parent-id", "type-id");
        assertThat(req.single("parent-id")).isEqualTo(new FieldValue.Root("requirements"));
        assertThat(req.identity().keySet()).containsExactly("name", "parent-id");

        GenNode cov = of(run, GenEntity.REQ_COVERAGE).getFirst();
        assertThat(cov.fields().keySet()).containsExactly("requirement-id", "test-id", "entity-type");
        assertThat(cov.identity().keySet()).containsExactly("requirement-id", "test-id", "entity-type");
        assertThat(cov.single("entity-type")).isEqualTo(new FieldValue.Literal("test"));
        assertThat(cov.level()).isEqualTo(2);
    }

    @Test
    @DisplayName("density 1 covers every requirement; density 0 creates no coverage at all")
    void densityBounds() {
        ResolvedRun full = resolve(1, 5, 6, 1.0);
        Set<FieldValue> covered = of(full, GenEntity.REQ_COVERAGE).stream()
                .map(n -> n.single("requirement-id")).collect(Collectors.toSet());
        assertThat(covered).hasSize(6);

        assertThat(of(resolve(1, 5, 6, 0.0), GenEntity.REQ_COVERAGE)).isEmpty();
        // No tests → nothing to cover, whatever the density.
        assertThat(of(resolve(0, 0, 6, 1.0), GenEntity.REQ_COVERAGE)).isEmpty();
    }

    @Test
    @DisplayName("type-id is only ever a subtype with has-direct-coverage=Y")
    void typeIdIsCoverable() {
        Set<String> coverable = Set.of("0", "3", "5", "6", "66");
        for (GenNode r : of(resolve(0, 0, 60, 0), GenEntity.REQUIREMENT)) {
            assertThat(((FieldValue.Literal) r.single("type-id")).value()).isIn(coverable);
        }
    }

    @Test
    @DisplayName("same inputs, same digest; a different seed, run id, anchor or context changes it")
    void digestTracksEverythingThatChangesTheRows() {
        String base = resolve(2, 2, 5, 0.7).digest();
        assertThat(resolve(2, 2, 5, 0.7).digest()).isEqualTo(base);

        GenerationPlan plan = GeneratorFixtures.plan(null, 2, 2, 5, 0.7, "MANUAL", ANCHOR);
        assertThat(resolver.resolve(plan, ctx, "000000", 43L).digest()).isNotEqualTo(base);
        assertThat(resolver.resolve(plan, ctx, "abcdef", 42L).digest()).isNotEqualTo(base);
        assertThat(resolver.resolve(plan.withDateAnchor(ANCHOR.plusDays(1)), ctx, "000000", 42L).digest())
                .isNotEqualTo(base);
        ProjectContext fewerTypes = GeneratorFixtures.sandboxContext(List.of(new AlmEntityType("MANUAL", "MANUAL")));
        assertThat(fewerTypes.fingerprint()).isNotEqualTo(ctx.fingerprint());
        assertThat(resolver.resolve(plan, fewerTypes, "000000", 42L).digest()).isNotEqualTo(base);
    }

    @Test
    @DisplayName("an unknown test subtype is a problem in the run, never an exception")
    void unknownSubtypeIsAProblem() {
        ResolvedRun run = resolver.resolve(
                GeneratorFixtures.plan(42L, 1, 1, 0, 0, "NO-SUCH-TYPE", ANCHOR), ctx, "000000", 42L);
        assertThat(run.problems()).singleElement().satisfies(p -> {
            assertThat(p.nodeKey()).isEqualTo(RowProblem.PLAN);
            assertThat(p.code()).isEqualTo("unknown-subtype");
            assertThat(p.detail()).contains("MANUAL");
        });
        assertThat(resolve(1, 1, 0, 0).problems()).isEmpty();
    }

    @Test
    @DisplayName("no test subtypes served: the subtype is sent unchecked and the run says so")
    void emptyTestTypesIsUnverifiedNotAProblem() {
        ResolvedRun run = resolver.resolve(GeneratorFixtures.plan(42L, 1, 1, 0, 0, "ANYTHING", ANCHOR),
                GeneratorFixtures.sandboxContext(List.of()), "000000", 42L);
        assertThat(run.problems()).isEmpty();
        assertThat(run.unverified()).anyMatch(u -> u.contains("'ANYTHING'"));
    }

    @Test
    @DisplayName("a seed that contradicts the plan's own is a caller bug")
    void seedMismatch() {
        assertThatThrownBy(() -> resolver.resolve(GeneratorFixtures.plan(1L, 1, 1, 1, 0, null, null),
                ctx, "000000", 2L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("requirements and coverage draw from their own streams: adding tests does not reshuffle requirement types")
    void labelledStreams() {
        List<FieldValue> few = of(resolve(1, 1, 8, 0.5), GenEntity.REQUIREMENT).stream()
                .map(n -> n.single("type-id")).toList();
        List<FieldValue> many = of(resolve(3, 4, 8, 0.5), GenEntity.REQUIREMENT).stream()
                .map(n -> n.single("type-id")).toList();
        assertThat(many).isEqualTo(few);
    }
}
