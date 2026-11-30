package ai.surgeone.altalm.bff.alm.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataClient;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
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
import ai.surgeone.altalm.bff.api.RecordService;
import ai.surgeone.altalm.bff.api.TabService;
import ai.surgeone.altalm.bff.generator.GeneratorGate;
import ai.surgeone.altalm.bff.generator.GeneratorProperties;
import ai.surgeone.altalm.bff.generator.GeneratorWriter;
import ai.surgeone.altalm.bff.generator.WritePermit;
import ai.surgeone.altalm.bff.generator.cleanup.CleanupPreview;
import ai.surgeone.altalm.bff.generator.cleanup.CleanupResult;
import ai.surgeone.altalm.bff.generator.cleanup.GeneratorCleaner;
import ai.surgeone.altalm.bff.generator.run.ManifestStore;
import java.nio.file.Path;
import java.time.Duration;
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
 * P4a S4's live check: the generator's cleanup removes one earlier run's rows from the sandbox, and
 * nothing else.
 *
 * <p><strong>This suite DELETES, in the sandbox only</strong>, and only rows of the run ids it is
 * given — never a default, never "all runs":
 * <ul>
 *   <li>{@code -Daltalm.cleanup.replay=<runId>} replays that run's manifest (from
 *       {@code -Daltalm.generator.manifestDir});</li>
 *   <li>{@code -Daltalm.cleanup.sweep=<runId>} sweeps that run by prefix, as if its manifest were
 *       lost.</li>
 * </ul>
 * Each test skips when its property is absent. Both preview first, require zero refused rows, delete
 * under a permit minted for that exact preview, and re-preview to show nothing of the run is left.
 *
 * <p>Tagged {@code contract}; run with the local BFF STOPPED (probe 13).
 */
@Tag("contract")
@EnabledIf("ai.surgeone.altalm.bff.alm.contract.AlmSandbox#credentialsAvailable")
class GeneratorCleanupContractTest {

    private static final AtomicInteger gets = new AtomicInteger();
    private static final AtomicInteger deletes = new AtomicInteger();
    private static final AtomicInteger others = new AtomicInteger();

    private static AlmSessionPool pool;
    private static AlmProjectRef sandbox;
    private static GeneratorGate gate;
    private static GeneratorCleaner cleaner;

    @BeforeAll
    static void setUp() {
        AlmCredentials credentials = AlmSandbox.credentials();
        RestClient plain = AlmSandbox.http();
        RestClient counted = plain.mutate().requestInterceptor((request, body, execution) -> {
            switch (request.getMethod().name()) {
                case "GET" -> gets.incrementAndGet();
                case "DELETE" -> deletes.incrementAndGet();
                default -> others.incrementAndGet();
            }
            return execution.execute(request, body);
        }).build();

        var auth = new AlmAuthClient(plain, credentials);
        pool = new AlmSessionPool(2, Duration.ofMinutes(60), auth::login, auth::logout);
        sandbox = AlmProjectRef.sandboxOf(credentials);
        AlmAccessPolicy policy = new AlmAccessPolicy(sandbox, Set.of()); // the sandbox and nothing else

        var entities = new AlmEntityClient(counted, credentials, pool, policy,
                new AlmReadRetry(3, Duration.ofMillis(250)), Duration.ofSeconds(30));
        var catalog = new AlmMetadataCatalog(
                new AlmMetadataClient(counted, credentials, pool, Duration.ofSeconds(30)), policy);
        var writes = new AlmWriteClient(counted, credentials, pool, policy,
                new AlmMetadataFieldResolver(catalog), Duration.ofSeconds(30));
        var records = new RecordService(writes, entities, catalog, new AlmWriteValidator(catalog),
                new AlmCommentWriter(entities, writes, catalog), policy);
        var tabs = new TabService(new GridService(entities, catalog, policy), entities, catalog, policy);

        GeneratorProperties props = new GeneratorProperties();
        props.setAllowedProjects(List.of(GeneratorProperties.SANDBOX));
        props.setExecuteEnabled(true); // THIS TEST ONLY
        props.setManifestDir(Path.of(System.getProperty("altalm.generator.manifestDir", "generator-runs")));
        gate = new GeneratorGate(props, policy);
        cleaner = new GeneratorCleaner(gate,
                new GeneratorWriter(gate, records, new LinkService(tabs, records)),
                new ManifestStore(props), entities);
    }

    @AfterAll
    static void tearDown() {
        if (pool != null) {
            pool.close();
        }
    }

    @Test
    @DisplayName("replaying a run's manifest removes exactly that run")
    void replay() {
        String runId = System.getProperty("altalm.cleanup.replay");
        assumeTrue(runId != null && !runId.isBlank(), "-Daltalm.cleanup.replay=<runId> not given");

        CleanupPreview preview = cleaner.previewReplay(sandbox, runId);
        CleanupResult result = execute(preview);

        CleanupPreview after = cleaner.previewReplay(sandbox, runId);
        assertThat(after.toDelete()).as("nothing of the run is left").isZero();
        assertThat(result.complete()).as(result.stoppedAt().orElse("")).isTrue();
    }

    @Test
    @DisplayName("sweeping a run by its prefix removes exactly that run, without its manifest")
    void sweep() {
        String runId = System.getProperty("altalm.cleanup.sweep");
        assumeTrue(runId != null && !runId.isBlank(), "-Daltalm.cleanup.sweep=<runId> not given");

        CleanupPreview preview = cleaner.previewSweep(sandbox, runId);
        CleanupResult result = execute(preview);

        CleanupPreview after = cleaner.previewSweep(sandbox, runId);
        assertThat(after.items()).as("the sweep finds nothing of the run").isEmpty();
        assertThat(result.complete()).as(result.stoppedAt().orElse("")).isTrue();
    }

    private CleanupResult execute(CleanupPreview preview) {
        AlmSandbox.say("cleanup preview " + preview.source() + " run " + preview.runId() + ": "
                + preview.items().size() + " rows (" + preview.toDelete() + " to delete), refused "
                + preview.refused());
        assertThat(preview.refused()).as("every row the query found is provably this run's").isEmpty();
        assertThat(preview.items()).as("the run has rows to clean up").isNotEmpty();
        int before = deletes.get();

        WritePermit permit = gate.permitCleanup(sandbox, preview.digest(), preview.runId(), preview.digest());
        CleanupResult result = cleaner.execute(permit, preview);

        AlmSandbox.say("cleanup result: deleted " + result.deleted() + ", already absent "
                + result.alreadyAbsent() + ", stopped " + result.stoppedAt().orElse("no") + "; "
                + (deletes.get() - before) + " DELETE requests, " + others.get() + " other non-GET");
        assertThat(others).as("cleanup sent no POST/PUT").hasValue(0);
        assertThat(deletes.get() - before).as("one DELETE per row still present").isEqualTo((int) preview.toDelete());
        return result;
    }
}
