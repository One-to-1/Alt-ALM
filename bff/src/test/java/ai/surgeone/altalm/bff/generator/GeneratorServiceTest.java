package ai.surgeone.altalm.bff.generator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.generator.cleanup.GeneratorCleaner;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.run.ManifestLine;
import ai.surgeone.altalm.bff.generator.run.ManifestStore;
import ai.surgeone.altalm.bff.generator.run.RunProgress;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link GeneratorService}: refusals are synchronous, the run is not, and status survives a restart.
 *
 * <p>The real gate, manifest store, executor, resolver, renderer and validator over the masked sandbox
 * fixtures; only the ALM edges are mocked — the context loader (reads), the writer (writes) and the
 * cleaner. A run here writes a real manifest into a temp dir.
 */
class GeneratorServiceTest {

    private static final LocalDate ANCHOR = LocalDate.of(2026, 1, 1);

    @TempDir
    Path dir;

    private ProjectContext context;
    private GeneratorProperties props;
    private ProjectContextLoader loader;
    private GeneratorWriter writer;
    private GeneratorCleaner cleaner;
    private ManifestStore store;
    private GeneratorService service;
    private final AtomicInteger nextId = new AtomicInteger(1000);

    /** When set, the first create blocks on it, after counting down {@link #inFirstWrite}. */
    private volatile CountDownLatch release;
    private final CountDownLatch inFirstWrite = new CountDownLatch(1);

    @BeforeEach
    void setUp() {
        context = GeneratorFixtures.sandboxContext();
        props = GeneratorFixtures.executingProperties(dir.resolve("runs"));
        loader = mock(ProjectContextLoader.class);
        when(loader.load(context.project())).thenReturn(context);
        writer = mock(GeneratorWriter.class);
        when(writer.create(any(), any(), anyMap(), anyMap())).thenAnswer(inv -> {
            CountDownLatch gate = release;
            if (gate != null && inFirstWrite.getCount() > 0) {
                inFirstWrite.countDown();
                gate.await(10, TimeUnit.SECONDS);
            }
            return new RowOutcome(RowOutcome.Kind.COMMITTED, Integer.toString(nextId.getAndIncrement()),
                    "COMMITTED", false, false, "", "committed", 1);
        });
        when(writer.link(any(), any(TabDto.Link.class), any(), anyString(), any(), anyString()))
                .thenAnswer(inv -> new RowOutcome(RowOutcome.Kind.VERIFIED_UNKNOWN,
                        Integer.toString(nextId.getAndIncrement()), "UNKNOWN", true, false,
                        "qccore.general-error", "verified", 2));
        cleaner = mock(GeneratorCleaner.class);
        service = serviceOver(props);
    }

    @AfterEach
    void tearDown() {
        if (release != null) {
            release.countDown();
        }
        service.shutdown();
    }

    private GeneratorService serviceOver(GeneratorProperties p) {
        store = new ManifestStore(p);
        GeneratorGate gate = GeneratorFixtures.gate(p, context.project());
        return new GeneratorService(gate, writer, loader, GeneratorFixtures.validator(context), store, cleaner);
    }

    private static GenerationPlan plan(Long seed) {
        return GeneratorFixtures.plan(seed, 1, 2, 2, 0.5, "MANUAL", null);
    }

    private static RunProgress await(GeneratorService s, String runId, RunProgress.State state) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        RunProgress p = s.status(runId);
        while (p.state() != state && System.nanoTime() < deadline) {
            Thread.onSpinWait();
            p = s.status(runId);
        }
        return p;
    }

    // ---- preview --------------------------------------------------------------------------------

    @Test
    @DisplayName("a preview for a project not on the allowlist is refused before any metadata is loaded")
    void previewRefusedWithoutReads() {
        GenerationPlan elsewhere = new GenerationPlan("OTHER", "PROJECT", 1L, plan(1L).counts(),
                plan(1L).density(), plan(1L).options());

        assertThatThrownBy(() -> service.preview(elsewhere))
                .isInstanceOfSatisfying(GeneratorRefusedException.class,
                        e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.NOT_ALLOWLISTED));
        verifyNoInteractions(loader);
    }

    @Test
    @DisplayName("a preview assigns a seed and stamps a date anchor, and echoes both in the plan")
    void previewStamps() {
        GeneratorService.Previewed p = service.preview(plan(null));

        assertThat(p.plan().seed()).isNotNull();
        assertThat(p.plan().options().dateAnchor()).isNotNull();
        assertThat(p.preview().seed()).isEqualTo(Long.toString(p.plan().seed()));
        assertThat(p.preview().runId()).matches("[0-9a-f]{6}");
        assertThat(p.project()).isEqualTo(context.project());
        verify(writer, never()).create(any(), any(), anyMap(), anyMap());
    }

    @Test
    @DisplayName("an anchor the plan already carries is kept, so a re-preview reproduces the run")
    void previewKeepsAnchor() {
        GenerationPlan anchored = plan(7L).withDateAnchor(ANCHOR);

        assertThat(service.preview(anchored).plan().options().dateAnchor()).isEqualTo(ANCHOR);
    }

    // ---- start and status -----------------------------------------------------------------------

    @Test
    @DisplayName("start returns before execution begins; status moves RUNNING -> FINISHED")
    void startIsAsynchronous() throws Exception {
        GeneratorService.Previewed p = service.preview(plan(42L));
        release = new CountDownLatch(1);

        String runId = service.start(p.plan(), p.preview().runId(), p.preview().digest());

        assertThat(runId).isEqualTo(p.preview().runId());
        assertThat(inFirstWrite.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(service.status(runId).state()).isEqualTo(RunProgress.State.RUNNING);
        assertThat(service.activeRun()).isEqualTo(runId);

        release.countDown();
        RunProgress done = await(service, runId, RunProgress.State.FINISHED);
        assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
        assertThat(done.done()).isEqualTo(done.total()).isPositive();
        assertThat(service.activeRun()).isNull();
    }

    @Test
    @DisplayName("a second start while one runs is refused RUN_IN_PROGRESS, on the caller's thread")
    void oneAtATime() throws Exception {
        GeneratorService.Previewed first = service.preview(plan(42L));
        GeneratorService.Previewed second = service.preview(plan(43L));
        release = new CountDownLatch(1);
        service.start(first.plan(), first.preview().runId(), first.preview().digest());
        assertThat(inFirstWrite.await(10, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> service.start(second.plan(), second.preview().runId(), second.preview().digest()))
                .isInstanceOfSatisfying(GeneratorRefusedException.class,
                        e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.RUN_IN_PROGRESS));
        assertThatThrownBy(() -> service.cleanup(context.project(), first.preview().runId(),
                GeneratorService.CleanupMode.REPLAY, false, null))
                .as("previewing a cleanup of the running run would open the manifest it appends to")
                .isInstanceOfSatisfying(GeneratorRefusedException.class,
                        e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.RUN_IN_PROGRESS));
        verifyNoInteractions(cleaner);
        release.countDown();
    }

    @Test
    @DisplayName("a stale digest is PLAN_CHANGED, nothing is written, and the slot is free again")
    void staleDigest() {
        GeneratorService.Previewed p = service.preview(plan(42L));

        assertThatThrownBy(() -> service.start(p.plan(), p.preview().runId(), "0".repeat(64)))
                .isInstanceOfSatisfying(GeneratorRefusedException.class,
                        e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.PLAN_CHANGED));
        assertThat(service.activeRun()).isNull();
        assertThat(store.snapshot(p.preview().runId())).isEmpty();
        verify(writer, never()).create(any(), any(), anyMap(), anyMap());
    }

    @Test
    @DisplayName("start with execution switched off is EXECUTE_DISABLED before any metadata is loaded")
    void executeDisabled() {
        GeneratorProperties dry = GeneratorFixtures.executingProperties(dir.resolve("dry"));
        dry.setExecuteEnabled(false);
        service.shutdown();
        service = serviceOver(dry);

        assertThatThrownBy(() -> service.start(plan(42L).withDateAnchor(ANCHOR), "abcdef", "x"))
                .isInstanceOfSatisfying(GeneratorRefusedException.class,
                        e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.EXECUTE_DISABLED));
        verifyNoInteractions(loader);
    }

    @Test
    @DisplayName("start without the echoed seed is MISSING_SEED; a run id that is not one is a 400")
    void startNeedsTheEcho() {
        assertThatThrownBy(() -> service.start(plan(null).withDateAnchor(ANCHOR), "abcdef", "x"))
                .isInstanceOfSatisfying(GeneratorRefusedException.class,
                        e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.MISSING_SEED));
        assertThatThrownBy(() -> service.start(plan(1L).withDateAnchor(ANCHOR), "../etc", "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.status("ABCDEF")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(loader);
    }

    @Test
    @DisplayName("a run id already used is RUN_EXISTS")
    void runExists() {
        GeneratorService.Previewed p = service.preview(plan(42L));
        service.start(p.plan(), p.preview().runId(), p.preview().digest());
        await(service, p.preview().runId(), RunProgress.State.FINISHED);

        assertThatThrownBy(() -> service.start(p.plan(), p.preview().runId(), p.preview().digest()))
                .isInstanceOfSatisfying(GeneratorRefusedException.class,
                        e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.RUN_EXISTS));
    }

    @Test
    @DisplayName("an unknown run is NoSuchRun")
    void unknownRun() {
        assertThatThrownBy(() -> service.status("abcdef")).isInstanceOf(GeneratorService.NoSuchRunException.class);
    }

    // ---- restart --------------------------------------------------------------------------------

    @Test
    @DisplayName("after a restart, a manifest with no terminal line and no live task is INTERRUPTED")
    void interrupted() {
        ManifestLine.Header header = new ManifestLine.Header(ManifestLine.VERSION, "abc123", 42L,
                "d".repeat(64), context.project().pseudonym(), props.getPrefix(),
                plan(42L).counts(), plan(42L).density(), "MANUAL", ANCHOR, 9, Instant.EPOCH);
        try (var m = store.create(header)) {
            m.append(new ManifestLine.Intent(1, "TFLD-001", "test-folders", Instant.EPOCH));
        }

        RunProgress p = serviceOver(props).status("abc123");

        assertThat(p.state()).isEqualTo(RunProgress.State.INTERRUPTED);
        assertThat(p.total()).isEqualTo(9);
        assertThat(p.done()).isZero();
        assertThat(p.currentKey()).isEqualTo("TFLD-001");
    }

    @Test
    @DisplayName("shutdown mid-run halts after the row in flight settles; the run is HALTED and resumable")
    void shutdownHaltsCleanly() throws Exception {
        GeneratorService.Previewed p = service.preview(plan(42L));
        String runId = p.preview().runId();
        release = new CountDownLatch(1);
        service.start(p.plan(), runId, p.preview().digest());
        assertThat(inFirstWrite.await(10, TimeUnit.SECONDS)).isTrue();

        Thread stopper = new Thread(service::shutdown);
        stopper.start();
        Thread.sleep(100); // let shutdown ask for the stop while the first row is in flight
        release.countDown();
        stopper.join(TimeUnit.SECONDS.toMillis(20));
        assertThat(stopper.isAlive()).isFalse();

        RunProgress afterRestart = serviceOver(props).status(runId);
        assertThat(afterRestart.state()).isEqualTo(RunProgress.State.HALTED);
        assertThat(afterRestart.done()).as("the row in flight settled before the stop").isEqualTo(1);
        assertThat(afterRestart.halt()).hasValueSatisfying(
                h -> assertThat(h.kind()).isEqualTo(RowOutcome.Kind.STOPPED));

        // ... and a restarted BFF resumes it to the end.
        GeneratorService restarted = serviceOver(props);
        try {
            assertThat(restarted.resume(context.project(), runId)).isEqualTo(runId);
            RunProgress done = await(restarted, runId, RunProgress.State.FINISHED);
            assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
            assertThat(done.done()).isEqualTo(done.total());
        } finally {
            restarted.shutdown();
        }
    }

    @Test
    @DisplayName("resume for a different project is PROJECT_MISMATCH before any ALM read")
    void resumeOtherProject() {
        GeneratorService.Previewed p = service.preview(plan(42L));
        service.start(p.plan(), p.preview().runId(), p.preview().digest());
        await(service, p.preview().runId(), RunProgress.State.FINISHED);

        GeneratorProperties both = GeneratorFixtures.executingProperties(dir.resolve("runs"));
        AlmProjectRef other = new AlmProjectRef("DOM", "OTHER");
        both.setAllowedProjects(List.of(GeneratorProperties.ENROLLED));
        GeneratorGate gate = new GeneratorGate(both,
                new ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy(context.project(), java.util.Set.of(other)));
        GeneratorService s = new GeneratorService(gate, writer, loader, GeneratorFixtures.validator(context),
                new ManifestStore(both), cleaner);
        try {
            assertThatThrownBy(() -> s.resume(other, p.preview().runId()))
                    .isInstanceOfSatisfying(GeneratorRefusedException.class,
                            e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.PROJECT_MISMATCH));
            verify(loader, never()).load(other);
        } finally {
            s.shutdown();
        }
    }

    // ---- cleanup --------------------------------------------------------------------------------

    @Test
    @DisplayName("executing a cleanup needs the approved preview's digest, and asks for it before any read")
    void cleanupNeedsDigest() {
        assertThatThrownBy(() -> service.cleanup(context.project(), "abcdef",
                GeneratorService.CleanupMode.REPLAY, true, null))
                .isInstanceOfSatisfying(GeneratorRefusedException.class,
                        e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.PLAN_CHANGED));
        verifyNoInteractions(cleaner);
    }

    @Test
    @DisplayName("@enrolled allowlists every enrolled project, and non-sandbox targets are on by default")
    void enrolledMeansEnrolled() {
        AlmProjectRef other = new AlmProjectRef("DOM", "OTHER");
        GeneratorProperties p = new GeneratorProperties();
        p.setAllowedProjects(List.of(GeneratorProperties.ENROLLED));
        GeneratorGate gate = new GeneratorGate(p,
                new ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy(context.project(), java.util.Set.of(other)));

        assertThat(gate.allowedProjects()).containsExactlyInAnyOrder(context.project(), other);
        assertThat(gate.requirePlannable(other)).isEqualTo(other);
        assertThatThrownBy(() -> gate.requirePlannable(new AlmProjectRef("DOM", "NOT-ENROLLED")))
                .isInstanceOfSatisfying(GeneratorRefusedException.class,
                        e -> assertThat(e.refusal().code()).isEqualTo(Refusal.Code.NOT_ALLOWLISTED));
        assertThat(new GeneratorProperties().getAllowedProjects()).as("still empty by default").isEmpty();
        assertThat(new GeneratorProperties().isExecuteEnabled()).as("still dry-run by default").isFalse();
    }

    @Test
    @DisplayName("config reports what may be offered, without touching ALM")
    void config() {
        GeneratorService.Config c = service.config(context.project());
        assertThat(c.plannable()).isTrue();
        assertThat(c.executable()).isTrue();
        assertThat(c.refusal()).isNull();

        GeneratorService.Config refused = service.config(new AlmProjectRef("X", "Y"));
        assertThat(refused.plannable()).isFalse();
        assertThat(refused.refusal().code()).isEqualTo(Refusal.Code.NOT_ALLOWLISTED);
        verifyNoInteractions(loader);
    }
}
