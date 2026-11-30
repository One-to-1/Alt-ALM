package ai.surgeone.altalm.bff.alm.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataClient;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.alm.session.AlmAuthClient;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import ai.surgeone.altalm.bff.api.GridService;
import ai.surgeone.altalm.bff.api.LinkShapes;
import ai.surgeone.altalm.bff.api.TabService;
import ai.surgeone.altalm.bff.generator.DryRunPreview;
import ai.surgeone.altalm.bff.generator.GeneratorGate;
import ai.surgeone.altalm.bff.generator.GeneratorProperties;
import ai.surgeone.altalm.bff.generator.GeneratorRefusedException;
import ai.surgeone.altalm.bff.generator.PreviewRenderer;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import ai.surgeone.altalm.bff.generator.ProjectContextLoader;
import ai.surgeone.altalm.bff.generator.Refusal;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.PlanResolver;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.web.client.RestClient;

/**
 * P4a S2's live check: a generator preview against the REAL sandbox metadata, through the real
 * catalog, tree roots, link shapes and write validator — and not one write.
 *
 * <p>Every ALM request the planner makes goes through a counting interceptor that fails the test on
 * any method but GET. Logins use a separate client (a login is a POST, and is not the planner's).
 *
 * <p>Tagged {@code contract}: opt in with {@code ./mvnw test -Pcontract}, with the local BFF stopped
 * (CLAUDE.md, 2026-08-20). Skips without {@code Secrets/}.
 */
@Tag("contract")
@EnabledIf("ai.surgeone.altalm.bff.alm.contract.AlmSandbox#credentialsAvailable")
class GeneratorPreviewContractTest {

    private static final AtomicInteger reads = new AtomicInteger();
    private static final AtomicInteger nonReads = new AtomicInteger();

    private static AlmSessionPool pool;
    private static AlmProjectRef sandbox;
    private static AlmProjectRef other;
    private static AlmMetadataCatalog catalog;
    private static ProjectContextLoader loader;
    private static GeneratorGate gate;

    @BeforeAll
    static void setUp() {
        AlmCredentials credentials = AlmSandbox.credentials();
        RestClient plain = AlmSandbox.http();
        RestClient counted = plain.mutate().requestInterceptor((request, body, execution) -> {
            if ("GET".equals(request.getMethod().name())) {
                reads.incrementAndGet();
            } else {
                nonReads.incrementAndGet();
            }
            return execution.execute(request, body);
        }).build();

        var auth = new AlmAuthClient(plain, credentials);
        pool = new AlmSessionPool(2, Duration.ofMinutes(60), auth::login, auth::logout);
        sandbox = AlmProjectRef.sandboxOf(credentials);
        // A second, enrolled-looking project that is NOT allowlisted. It is never contacted: the
        // gate must refuse it before any request, which is what this test checks.
        other = new AlmProjectRef(sandbox.domain(), sandbox.project() + "-NOT-ALLOWLISTED");
        AlmAccessPolicy policy = new AlmAccessPolicy(sandbox, Set.of(other));

        var entities = new AlmEntityClient(counted, credentials, pool, policy,
                new AlmReadRetry(3, Duration.ofMillis(250)), Duration.ofSeconds(30));
        catalog = new AlmMetadataCatalog(
                new AlmMetadataClient(counted, credentials, pool, Duration.ofSeconds(30)), policy);
        var tabs = new TabService(new GridService(entities, catalog, policy), entities, catalog, policy);

        GeneratorProperties props = new GeneratorProperties();
        props.setAllowedProjects(List.of(GeneratorProperties.SANDBOX));
        gate = new GeneratorGate(props, policy);
        loader = new ProjectContextLoader(catalog, entities, new LinkShapes(tabs), gate);
    }

    @AfterAll
    static void tearDown() {
        if (pool != null) {
            pool.close();
        }
    }

    @Test
    @DisplayName("a 50-row preview resolves against live metadata with zero problems and zero writes")
    void previewAgainstTheSandbox() {
        ProjectContext context = loader.load(sandbox);

        // Probe 15 / 42: requirements root 0; test-folders found by the [0] fallback.
        assertThat(context.rootId("requirements")).isEqualTo("0");
        assertThat(context.rootId("test-folders")).matches("\\d+").isNotEqualTo("-1");
        // Probe 42: the 18 test subtypes are really there now that the parser reads both shapes.
        assertThat(context.testTypes()).extracting(t -> t.id()).contains("MANUAL");

        GenerationPlan plan = new GenerationPlan(sandbox.domain(), sandbox.project(), 42L,
                new GenerationPlan.Counts(3, 4, 10), new GenerationPlan.Density(0.5),
                new GenerationPlan.Options("MANUAL", LocalDate.of(2026, 1, 1)));
        gate.checkPlan(plan);
        ResolvedRun run = new PlanResolver(gate.properties().getPrefix())
                .resolve(plan, context, "000000", 42L);
        DryRunPreview preview = new PreviewRenderer().render(run, context, new AlmWriteValidator(catalog));

        AlmSandbox.say("preview: " + preview.counts() + ", ~" + preview.estimatedRequests()
                + " requests, " + preview.problems().size() + " problems, unverified="
                + preview.unverified().size());
        assertThat(preview.problems()).as("the real validator accepts every planned row").isEmpty();
        assertThat(preview.samples().get("requirements"))
                .extracting(DryRunPreview.SampleField::field)
                .startsWith("name", "parent-id", "type-id"); // api-ref §6.1 order, from AlmEntityBody
        assertThat(nonReads).as("the planner sent no POST/PUT/DELETE").hasValue(0);
        assertThat(reads.get()).as("it did read").isPositive();
    }

    @Test
    @DisplayName("a project that is not allowlisted is refused before a single request")
    void refusedBeforeAnyRequest() {
        int before = reads.get() + nonReads.get();

        assertThatThrownBy(() -> loader.load(other))
                .isInstanceOf(GeneratorRefusedException.class)
                .satisfies(e -> assertThat(((GeneratorRefusedException) e).refusal().code())
                        .isEqualTo(Refusal.Code.NOT_ALLOWLISTED));

        assertThat(reads.get() + nonReads.get()).isEqualTo(before);
    }
}
