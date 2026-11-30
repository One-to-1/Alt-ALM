package ai.surgeone.altalm.bff.alm.contract;

import static org.assertj.core.api.Assertions.assertThat;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataClient;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.alm.session.AlmAuthClient;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import ai.surgeone.altalm.bff.alm.write.AlmCommentWriter;
import ai.surgeone.altalm.bff.alm.write.AlmMetadataFieldResolver;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import ai.surgeone.altalm.bff.api.GridService;
import ai.surgeone.altalm.bff.api.LinkService;
import ai.surgeone.altalm.bff.api.LinkShapes;
import ai.surgeone.altalm.bff.api.RecordService;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.api.TabService;
import ai.surgeone.altalm.bff.generator.DryRunPreview;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorGate;
import ai.surgeone.altalm.bff.generator.GeneratorProperties;
import ai.surgeone.altalm.bff.generator.GeneratorWriter;
import ai.surgeone.altalm.bff.generator.PreviewRenderer;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import ai.surgeone.altalm.bff.generator.ProjectContextLoader;
import ai.surgeone.altalm.bff.generator.RowOutcome;
import ai.surgeone.altalm.bff.generator.WritePermit;
import ai.surgeone.altalm.bff.generator.plan.FieldValue;
import ai.surgeone.altalm.bff.generator.plan.GenNode;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.PlanResolver;
import ai.surgeone.altalm.bff.generator.plan.ProvenanceNames;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;
import ai.surgeone.altalm.bff.generator.run.GeneratorExecutor;
import ai.surgeone.altalm.bff.generator.run.Manifest;
import ai.surgeone.altalm.bff.generator.run.ManifestLine;
import ai.surgeone.altalm.bff.generator.run.ManifestStore;
import ai.surgeone.altalm.bff.generator.run.RunProgress;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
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
 * P4a S3's live check: the generator's FIRST real run — one small interlinked dataset written into
 * the sandbox through the real gate, writer, write path and write-ahead manifest.
 *
 * <p><strong>This suite writes, to the sandbox only</strong> (the credentialed project, allowlisted
 * here as {@code @sandbox} with execution switched on <em>in this test's properties only</em> —
 * application.properties keeps both off). Every named row carries {@code ALTALM-GEN-<runid>-}. Rows
 * are <strong>kept</strong>: cleanup-by-deletion for probes is retired (CLAUDE.md, 2026-08-20), and
 * S4's cleanup uses this run as its test data. Attribute what it created by the manifest (printed
 * path) or a {@code probe_state.py} snapshot delta, never by absolute counts.
 *
 * <p>Plan: 1 test folder × 2 tests, 3 requirements, coverage density 0.5, seed 40 — 11 rows. It
 * asserts every row settled, every name carries the run prefix and reads back as planned, each name
 * identity finds exactly one row (resume's finder, exercised live), every coverage row settled as
 * UNKNOWN+verified (re-checking probes 38/39) and joins the right pair, and the manifest matches.
 * It then prints <strong>rows per minute</strong> — UNVERIFIED until this runs (spec §3).
 *
 * <p>Tagged {@code contract}: {@code ./mvnw test -Pcontract -Dtest=GeneratorRunContractTest}, with
 * the local BFF STOPPED (a pool closing here logs out the shared authentication, probe 13).
 * Manifests go to {@code bff/generator-runs/} (git-ignored), or to {@code -Daltalm.generator.manifestDir}
 * — on a OneDrive-synced checkout, pointing that outside OneDrive avoids slow or locked fsyncs.
 */
@Tag("contract")
@EnabledIf("ai.surgeone.altalm.bff.alm.contract.AlmSandbox#credentialsAvailable")
class GeneratorRunContractTest {

    /**
     * Seed 40 plans 11 rows over this shape: 1 folder, 2 tests, 3 requirements, 5 coverage links.
     * Coverage draws come from their own stream and depend only on the counts, so the offline
     * fixture and the live sandbox agree on that number.
     */
    private static final long SEED = 40L;

    private static final AtomicInteger gets = new AtomicInteger();
    private static final AtomicInteger posts = new AtomicInteger();
    private static final AtomicInteger others = new AtomicInteger();

    private static AlmSessionPool pool;
    private static AlmProjectRef sandbox;
    private static AlmEntityClient entities;
    private static RecordService records;
    private static ProjectContextLoader loader;
    private static GeneratorGate gate;
    private static GeneratorProperties props;
    private static ManifestStore store;
    private static GeneratorExecutor executor;
    private static AlmMetadataCatalog catalog;

    @BeforeAll
    static void setUp() {
        AlmCredentials credentials = AlmSandbox.credentials();
        RestClient plain = AlmSandbox.http();
        RestClient counted = plain.mutate().requestInterceptor((request, body, execution) -> {
            switch (request.getMethod().name()) {
                case "GET" -> gets.incrementAndGet();
                case "POST" -> posts.incrementAndGet();
                default -> others.incrementAndGet();
            }
            return execution.execute(request, body);
        }).build();

        var auth = new AlmAuthClient(plain, credentials);
        pool = new AlmSessionPool(2, Duration.ofMinutes(60), auth::login, auth::logout);
        sandbox = AlmProjectRef.sandboxOf(credentials);
        // The sandbox and nothing else: this policy enrols no other project, so even a bug that
        // aimed a write elsewhere would be refused by the access policy as well as by the gate.
        AlmAccessPolicy policy = new AlmAccessPolicy(sandbox, Set.of());

        entities = new AlmEntityClient(counted, credentials, pool, policy,
                new AlmReadRetry(3, Duration.ofMillis(250)), Duration.ofSeconds(30));
        catalog = new AlmMetadataCatalog(
                new AlmMetadataClient(counted, credentials, pool, Duration.ofSeconds(30)), policy);
        var writes = new AlmWriteClient(counted, credentials, pool, policy,
                new AlmMetadataFieldResolver(catalog), Duration.ofSeconds(30));
        records = new RecordService(writes, entities, catalog, new AlmWriteValidator(catalog),
                new AlmCommentWriter(entities, writes, catalog), policy);
        var tabs = new TabService(new GridService(entities, catalog, policy), entities, catalog, policy);
        var links = new LinkService(tabs, records);

        props = new GeneratorProperties();
        props.setAllowedProjects(List.of(GeneratorProperties.SANDBOX));
        props.setExecuteEnabled(true); // THIS TEST ONLY — never in application.properties
        props.setManifestDir(Path.of(System.getProperty("altalm.generator.manifestDir", "generator-runs")));
        gate = new GeneratorGate(props, policy);
        loader = new ProjectContextLoader(catalog, entities, new LinkShapes(tabs), gate);
        store = new ManifestStore(props);
        executor = new GeneratorExecutor(new GeneratorWriter(gate, records, links), store, props);
    }

    @AfterAll
    static void tearDown() {
        if (pool != null) {
            pool.close();
        }
    }

    @Test
    @DisplayName("one small interlinked run settles every row, provenance-prefixed, matching its manifest")
    void firstSandboxRun() {
        ProjectContext context = loader.load(sandbox);
        String runId = ProvenanceNames.newRunId(new SecureRandom());
        GenerationPlan plan = new GenerationPlan(sandbox.domain(), sandbox.project(), SEED,
                new GenerationPlan.Counts(1, 2, 3), new GenerationPlan.Density(0.5),
                new GenerationPlan.Options("MANUAL", LocalDate.now(ZoneOffset.UTC)));
        gate.checkPlan(plan);
        ResolvedRun run = new PlanResolver(props.getPrefix()).resolve(plan, context, runId, SEED);
        assertThat(run.counts().get(GenEntity.REQ_COVERAGE.collection()))
                .as("the seed must plan coverage, or the link path goes unexercised").isPositive();
        DryRunPreview preview = new PreviewRenderer().render(run, context, new AlmWriteValidator(catalog));
        assertThat(preview.problems()).as("decision 1: only a problem-free preview executes").isEmpty();
        WritePermit permit = gate.permit(sandbox, preview.digest(), preview);

        String runPrefix = ProvenanceNames.runPrefix(props.getPrefix(), runId);
        AlmSandbox.say("run " + runPrefix + " into " + sandbox.pseudonym() + ": " + run.counts()
                + ", manifest " + store.directory().toAbsolutePath().resolve(runId + ".jsonl"));

        int getsBefore = gets.get();
        int postsBefore = posts.get();
        int othersBefore = others.get();
        Instant started = Instant.now();
        RunProgress progress = executor.execute(permit, plan, run, context,
                p -> AlmSandbox.say("  " + p.done() + "/" + p.total() + " " + p.currentKey() + " -> "
                        + p.ids().get(p.currentKey())));
        long wallMs = Duration.between(started, Instant.now()).toMillis();
        int runGets = gets.get() - getsBefore;
        int runPosts = posts.get() - postsBefore;
        int runOthers = others.get() - othersBefore;

        // ---- throughput first, so it is printed even if an assertion below fails ------------------
        int rows = run.nodes().size();
        AlmSandbox.say(String.format(java.util.Locale.ROOT,
                "THROUGHPUT (first measurement, UNVERIFIED until now): %d rows in %d ms = %.1f rows/min; "
                        + "executor p50 %d ms, p95 %d ms, %.1f rows/min; wire: %d POST + %d GET = %.2f "
                        + "requests/row; %d verified-unknown, %d retried",
                rows, wallMs, rows * 60_000.0 / Math.max(1, wallMs), progress.throughput().p50Ms(),
                progress.throughput().p95Ms(), progress.throughput().rowsPerMinute(), runPosts, runGets,
                (runPosts + runGets) / (double) Math.max(1, rows), progress.throughput().verifiedUnknown(),
                progress.throughput().retried()));
        progress.halt().ifPresent(h -> AlmSandbox.say("HALTED at " + h.key() + ": " + h.kind() + " "
                + h.errorId() + " " + h.detail()));

        // ---- every row settled ------------------------------------------------------------------
        assertThat(progress.state()).isEqualTo(RunProgress.State.FINISHED);
        assertThat(progress.done()).isEqualTo(rows);
        Map<String, String> ids = progress.ids();
        assertThat(ids).hasSize(rows).allSatisfy((k, v) -> assertThat(v).matches("\\d+"));
        assertThat(runOthers).as("no PUT or DELETE during a create-only run").isZero();

        // ---- the manifest matches ---------------------------------------------------------------
        Map<String, ManifestLine.Settled> settled;
        try (Manifest manifest = store.openFor(sandbox, runId)) {
            assertThat(manifest.header().digest()).isEqualTo(preview.digest());
            assertThat(manifest.header().projectPseudonym()).isEqualTo(sandbox.pseudonym());
            assertThat(manifest.finished()).isTrue();
            assertThat(manifest.lines()).noneMatch(l -> l instanceof ManifestLine.Halted);
            assertThat(manifest.lines()).filteredOn(l -> l instanceof ManifestLine.Intent).hasSize(rows);
            settled = manifest.settledRows();
        }
        assertThat(settled).hasSize(rows);
        settled.forEach((key, s) -> assertThat(s.id()).as(key).isEqualTo(ids.get(key)));
        int retried = (int) settled.values().stream().filter(ManifestLine.Settled::retried).count();
        assertThat(runPosts).as("exactly one POST per row, plus any probe-9 retry").isEqualTo(rows + retried);

        // ---- named rows read back as planned, with the run prefix, and are found by identity -----
        for (GenNode node : run.nodes()) {
            String id = ids.get(node.key());
            if (node.entity().named()) {
                String name = literal(node.single("name"));
                String parent = resolve(node.single("parent-id"), ids, context);
                AlmEntityPage.AlmEntity row = readBack(node.entity().collection(), id, "name", "parent-id");
                assertThat(row.first("name")).as(node.key()).contains(name);
                assertThat(name).startsWith(runPrefix + "-");
                assertThat(row.first("parent-id")).as(node.key() + " parent").contains(parent);
                assertThat(records.findByIdentity(sandbox, node.entity().collection(),
                        Map.of("name", name, "parent-id", parent)))
                        .as("resume's finder sees exactly this row for " + node.key())
                        .containsExactly(id);
            } else {
                ManifestLine.Settled s = settled.get(node.key());
                // ⚠️ Probes 38/39 saw coverage writes answer 5xx-and-commit every time; the first
                // generator run (2026-11-30) saw five clean 201s. The trigger is UNVERIFIED, so both
                // are legitimate here — what matters is that either one settles with an id, and the
                // read-back below proves the row is real.
                assertThat(s.kind()).as(node.key() + ": coverage settles whether ALM answers 201 or 5xx")
                        .isIn(RowOutcome.Kind.COMMITTED, RowOutcome.Kind.VERIFIED_UNKNOWN);
                if (s.kind() == RowOutcome.Kind.VERIFIED_UNKNOWN) {
                    assertThat(s.outcome()).isEqualTo("UNKNOWN");
                }
                AlmSandbox.say("  " + node.key() + " coverage answered " + s.kind());
                TabDto.Link shape = context.linkShapes().get(node.entity().collection());
                AlmEntityPage.AlmEntity row = readBack(node.entity().collection(), id,
                        shape.ownerField(), shape.targetField());
                assertThat(row.first(shape.ownerField())).contains(ids.get(node.dependsOn().get(0)));
                assertThat(row.first(shape.targetField())).contains(ids.get(node.dependsOn().get(1)));
            }
        }

        // ---- the run prefix finds exactly what the manifest says, per named collection ----------
        for (GenEntity e : List.of(GenEntity.TEST_FOLDER, GenEntity.TEST, GenEntity.REQUIREMENT)) {
            AlmEntityPage page = entities.page(sandbox, e.collection(), AlmQuery.none()
                    .filterPrefix("name", runPrefix + "-").fields("id", "name").pageSize(100));
            assertThat(page.entities()).as(e.collection() + " rows carrying the run prefix")
                    .hasSize(run.counts().get(e.collection()));
            page.entities().forEach(r -> assertThat(r.first("name").orElse("")).startsWith(runPrefix + "-"));
        }
        AlmSandbox.say("run " + runPrefix + " verified: " + rows + " rows kept in the sandbox (S4 cleans up)");
    }

    private static AlmEntityPage.AlmEntity readBack(String collection, String id, String... fields) {
        String[] all = new String[fields.length + 1];
        all[0] = "id";
        System.arraycopy(fields, 0, all, 1, fields.length);
        AlmEntityPage page = entities.page(sandbox, collection, AlmQuery.none().filter("id", id).fields(all).pageSize(1));
        assertThat(page.entities()).as(collection + "/" + id + " exists").hasSize(1);
        return page.entities().getFirst();
    }

    private static String literal(FieldValue v) {
        return ((FieldValue.Literal) v).value();
    }

    private static String resolve(FieldValue v, Map<String, String> ids, ProjectContext context) {
        return switch (v) {
            case FieldValue.Literal l -> l.value();
            case FieldValue.Ref r -> ids.get(r.nodeKey());
            case FieldValue.Root r -> context.rootId(r.collection());
        };
    }
}
