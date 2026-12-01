package ai.surgeone.altalm.bff.generator.run;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.GeneratorRefusedException;
import ai.surgeone.altalm.bff.generator.Refusal;
import ai.surgeone.altalm.bff.generator.RowOutcome;
import ai.surgeone.altalm.bff.generator.WritePermit;
import ai.surgeone.altalm.bff.generator.plan.GenNode;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The row loop: write-ahead order, substitution, halting, one run at a time. Scripted writer, no ALM. */
class GeneratorExecutorTest {

    @TempDir
    Path dir;

    /** 1 folder × 2 tests, 3 requirements, every requirement covered — coverage rows guaranteed. */
    private static final GenerationPlan PLAN = ExecutorRig.plan(42L, 1, 2, 3, 1.0);

    @Test
    @DisplayName("a full run settles every row, with an Intent on disk before each write and a Settled after")
    void happyPath() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        List<RunProgress> seen = new ArrayList<>();

        RunProgress done = rig.executor.execute(rig.permit(run), PLAN, run, rig.context, seen::add);

        assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
        assertThat(done.done()).isEqualTo(run.nodes().size()).isEqualTo(done.total());
        assertThat(done.ids()).containsOnlyKeys(run.nodes().stream().map(GenNode::key).toList());
        assertThat(seen).last().extracting(RunProgress::state).isEqualTo(RunProgress.State.FINISHED);
        // Write-ahead: at every single write call, the manifest's last durable line was an Intent.
        assertThat(rig.lastLineAtCall).hasSize(run.nodes().size()).containsOnly("intent");

        List<ManifestLine> lines = rig.manifestLines();
        assertThat(lines.getFirst()).isInstanceOf(ManifestLine.Header.class);
        assertThat(lines.getLast()).isInstanceOf(ManifestLine.Finished.class);
        List<ManifestLine> rows = lines.subList(1, lines.size() - 1);
        assertThat(rows).hasSize(2 * run.nodes().size());
        for (int i = 0; i < run.nodes().size(); i++) {
            String key = run.nodes().get(i).key();
            assertThat(rows.get(2 * i)).isInstanceOfSatisfying(ManifestLine.Intent.class,
                    in -> assertThat(in.key()).isEqualTo(key));
            assertThat(rows.get(2 * i + 1)).isInstanceOfSatisfying(ManifestLine.Settled.class,
                    s -> {
                        assertThat(s.key()).isEqualTo(key);
                        assertThat(s.settles()).isTrue();
                        assertThat(s.id()).isEqualTo(done.ids().get(key));
                    });
        }
        ManifestLine.Header header = (ManifestLine.Header) lines.getFirst();
        assertThat(header.digest()).isEqualTo(run.digest());
        assertThat(header.projectPseudonym()).isEqualTo(rig.context.project().pseudonym());
        assertThat(header.totalRows()).isEqualTo(run.nodes().size());
    }

    @Test
    @DisplayName("each row is ONE write carrying one entity (probe 29): creates for named rows, links for coverage")
    void oneWritePerRow() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        rig.executor.execute(rig.permit(run), PLAN, run, rig.context, null);

        long named = run.nodes().stream().filter(n -> n.entity().named()).count();
        long coverage = run.nodes().size() - named;
        assertThat(coverage).isPositive();
        verify(rig.writer, times((int) named)).create(any(), any(), anyMap(), anyMap());
        verify(rig.writer, times((int) coverage)).link(any(), any(), any(), anyString(), any(), anyString());
        verify(rig.writer, never()).find(any(), any(), anyMap());
    }

    @Test
    @DisplayName("S7: step-parameters go through createValue; each defect link through the ONE shape its far end matches")
    void s7Paths() {
        ExecutorRig rig = new ExecutorRig(dir);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", 42L,
                new GenerationPlan.Counts(1, 2, 2, 1, 0, 0, 0, 0, 0, 3, 2, 4),
                new GenerationPlan.Density(0.5, 0, 0.5, 1.0),
                new GenerationPlan.Options("MANUAL", ExecutorRig.ANCHOR));
        ResolvedRun run = rig.resolve(plan);
        RunProgress done = rig.executor.execute(rig.permit(run), plan, run, rig.context, null);

        assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
        long values = run.nodes().stream().filter(n -> n.entity() == GenEntity.STEP_PARAMETER).count();
        long defectLinks = run.nodes().stream().filter(n -> n.entity() == GenEntity.DEFECT_LINK).count();
        assertThat(values).isPositive();
        assertThat(defectLinks).isPositive();
        verify(rig.writer, times((int) values)).createValue(any(), org.mockito.ArgumentMatchers.eq(GenEntity.STEP_PARAMETER),
                anyMap(), anyMap());
        org.mockito.ArgumentCaptor<ai.surgeone.altalm.bff.api.TabDto.Link> shapes =
                org.mockito.ArgumentCaptor.forClass(ai.surgeone.altalm.bff.api.TabDto.Link.class);
        org.mockito.ArgumentCaptor<GenEntity> targets = org.mockito.ArgumentCaptor.forClass(GenEntity.class);
        verify(rig.writer, org.mockito.Mockito.atLeast(1)).link(any(), shapes.capture(), any(), anyString(),
                targets.capture(), anyString());
        for (int i = 0; i < shapes.getAllValues().size(); i++) {
            var shape = shapes.getAllValues().get(i);
            if (shape.collection().equals("defect-links")) {
                assertThat(shape.fixed().get("second-endpoint-type")).isEqualTo(targets.getAllValues().get(i).entity());
            }
        }
    }

    @Test
    @DisplayName("Refs become settled ids and Roots the context's root ids")
    @SuppressWarnings("unchecked")
    void substitution() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        RunProgress done = rig.executor.execute(rig.permit(run), PLAN, run, rig.context, null);

        ArgumentCaptor<GenEntity> entities = ArgumentCaptor.forClass(GenEntity.class);
        ArgumentCaptor<Map<String, List<String>>> bodies = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Map<String, String>> identities = ArgumentCaptor.forClass(Map.class);
        verify(rig.writer, atLeastOnce()).create(any(), entities.capture(), bodies.capture(), identities.capture());

        String folderId = done.ids().get("TFLD-001");
        for (int i = 0; i < entities.getAllValues().size(); i++) {
            Map<String, List<String>> body = bodies.getAllValues().get(i);
            Map<String, String> identity = identities.getAllValues().get(i);
            String expectedParent = switch (entities.getAllValues().get(i)) {
                case TEST_FOLDER -> "2";   // the test-folder root, from the context
                case REQUIREMENT -> "0";   // the requirement root
                case TEST -> folderId;     // the planned folder's settled id
                default -> throw new AssertionError();
            };
            assertThat(body.get("parent-id")).containsExactly(expectedParent);
            assertThat(identity).containsEntry("parent-id", expectedParent)
                    .containsEntry("name", body.get("name").getFirst());
            assertThat(body.get("name").getFirst()).startsWith("ALTALM-GEN-" + ExecutorRig.RUN_ID + "-");
            body.values().forEach(v -> assertThat(v).hasSize(1));
        }

        // Coverage: owner = the requirement's id, target = the test's id, entity types passed through.
        ArgumentCaptor<String> owners = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> targets = ArgumentCaptor.forClass(String.class);
        verify(rig.writer, atLeastOnce()).link(any(), any(TabDto.Link.class), eq(GenEntity.REQUIREMENT),
                owners.capture(), eq(GenEntity.TEST), targets.capture());
        List<GenNode> coverage = run.nodes().stream().filter(n -> n.entity() == GenEntity.REQ_COVERAGE).toList();
        for (int i = 0; i < coverage.size(); i++) {
            GenNode c = coverage.get(i);
            assertThat(owners.getAllValues().get(i)).isEqualTo(done.ids().get(c.dependsOn().get(0)));
            assertThat(targets.getAllValues().get(i)).isEqualTo(done.ids().get(c.dependsOn().get(1)));
        }
    }

    @Test
    @DisplayName("⚠️ coverage settles as UNKNOWN+verified (probes 38/39): recorded honestly, not a halt")
    void coverageVerifiedUnknownSettles() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        RunProgress done = rig.executor.execute(rig.permit(run), PLAN, run, rig.context, null);

        assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
        List<ManifestLine.Settled> coverage = rig.manifestLines().stream()
                .filter(l -> l instanceof ManifestLine.Settled s && s.collection().equals("requirement-coverages"))
                .map(l -> (ManifestLine.Settled) l).toList();
        assertThat(coverage).isNotEmpty().allSatisfy(s -> {
            assertThat(s.kind()).isEqualTo(RowOutcome.Kind.VERIFIED_UNKNOWN);
            assertThat(s.outcome()).isEqualTo("UNKNOWN");
            assertThat(s.verified()).isTrue();
            assertThat(s.id()).isNotBlank();
        });
        assertThat(done.throughput().verifiedUnknown()).isEqualTo(coverage.size());
    }

    @ParameterizedTest(name = "{0} halts the run")
    @EnumSource(value = RowOutcome.Kind.class,
            names = {"UNRESOLVED_UNKNOWN", "REJECTED", "NOT_SENT", "MAY_HAVE_COMMITTED"})
    @DisplayName("a row that does not settle halts the run: nothing after it is sent")
    void halts(RowOutcome.Kind kind) {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        int failAt = 3; // the third write call
        AtomicInteger calls = new AtomicInteger();
        when(rig.writer.create(any(), any(), anyMap(), anyMap())).thenAnswer(inv ->
                calls.incrementAndGet() == failAt ? ExecutorRig.failing(kind) : rig.committed());

        RunProgress halted = rig.executor.execute(rig.permit(run), PLAN, run, rig.context, null);

        String haltedKey = run.nodes().get(failAt - 1).key();
        assertThat(halted.state()).isEqualTo(RunProgress.State.HALTED);
        assertThat(halted.halt()).hasValueSatisfying(h -> {
            assertThat(h.key()).isEqualTo(haltedKey);
            assertThat(h.kind()).isEqualTo(kind);
        });
        assertThat(halted.done()).isEqualTo(failAt - 1);
        assertThat(calls).hasValue(failAt);
        verify(rig.writer, never()).link(any(), any(), any(), anyString(), any(), anyString());

        List<ManifestLine> lines = rig.manifestLines();
        assertThat(lines.getLast()).isInstanceOf(ManifestLine.Halted.class);
        assertThat(lines).noneMatch(l -> l instanceof ManifestLine.Finished);
        assertThat(lines).filteredOn(l -> l instanceof ManifestLine.Intent).hasSize(failAt);
    }

    @Test
    @DisplayName("refusals come before the manifest exists: PLAN_CHANGED, PROJECT_MISMATCH — and RUN_EXISTS")
    void refusalsCreateNoFile() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        WritePermit permit = rig.permit(run);

        ResolvedRun other = rig.resolve(ExecutorRig.plan(43L, 1, 2, 3, 1.0));
        assertThat(code(() -> rig.executor.execute(permit, PLAN, other, rig.context, null)))
                .isEqualTo(Refusal.Code.PLAN_CHANGED);
        assertThat(code(() -> rig.executor.execute(permit, ExecutorRig.plan(43L, 1, 2, 3, 1.0), run,
                rig.context, null))).isEqualTo(Refusal.Code.PLAN_CHANGED);
        // Same seed, different counts: the header would record a plan that cannot be resumed.
        assertThat(code(() -> rig.executor.execute(permit, ExecutorRig.plan(42L, 1, 2, 4, 1.0), run,
                rig.context, null))).isEqualTo(Refusal.Code.PLAN_CHANGED);
        assertThat(code(() -> rig.executor.execute(permit, PLAN, run,
                ExecutorRig.contextFor(new AlmProjectRef("DOM", "ELSEWHERE")), null)))
                .isEqualTo(Refusal.Code.PROJECT_MISMATCH);
        assertThat(Files.exists(rig.manifestFile())).isFalse();
        verifyNoInteractions(rig.writer);

        rig.executor.execute(permit, PLAN, run, rig.context, null);
        assertThat(code(() -> rig.executor.execute(permit, PLAN, run, rig.context, null)))
                .isEqualTo(Refusal.Code.RUN_EXISTS);
        assertThat(rig.executor.running()).isFalse();
    }

    @Test
    @DisplayName("one run at a time: a second execute while one runs is RUN_IN_PROGRESS")
    void oneAtATime() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        WritePermit permit = rig.permit(run);
        AtomicReference<Refusal.Code> second = new AtomicReference<>();

        rig.executor.execute(permit, PLAN, run, rig.context, progress -> {
            if (second.get() == null) {
                second.set(code(() -> rig.executor.execute(permit, PLAN, run, rig.context, null)));
            }
        });

        assertThat(second).hasValue(Refusal.Code.RUN_IN_PROGRESS);
        assertThat(rig.executor.running()).isFalse();
    }

    @Test
    @DisplayName("an interrupt between rows stops the run cleanly, as a resumable halt")
    void interruptStops() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        try {
            RunProgress stopped = rig.executor.execute(rig.permit(run), PLAN, run, rig.context,
                    progress -> Thread.currentThread().interrupt());
            assertThat(stopped.state()).isEqualTo(RunProgress.State.HALTED);
            assertThat(stopped.done()).isEqualTo(1);
            assertThat(stopped.halt()).hasValueSatisfying(h -> assertThat(h.kind()).isEqualTo(RowOutcome.Kind.STOPPED));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("throughput counts this session's rows, requests and verified-unknowns")
    void throughput() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        RunProgress done = rig.executor.execute(rig.permit(run), PLAN, run, rig.context, null);

        Throughput t = done.throughput();
        long coverage = run.nodes().stream().filter(n -> !n.entity().named()).count();
        assertThat(t.rows()).isEqualTo(run.nodes().size());
        assertThat(t.requests()).isEqualTo((int) (run.nodes().size() + coverage));
        assertThat(t.p50Ms()).isPositive();
        assertThat(t.p95Ms()).isGreaterThanOrEqualTo(t.p50Ms());
        assertThat(t.rowsPerMinute()).isPositive();
    }

    @Test
    @DisplayName("a run whose permit came from a preview with problems is impossible: the gate refuses it")
    void problemsNeverReachTheExecutor() {
        ExecutorRig rig = new ExecutorRig(dir);
        GenerationPlan bad = GeneratorFixtures.plan(42L, 1, 2, 3, 1.0, "NO-SUCH-SUBTYPE", ExecutorRig.ANCHOR);
        ResolvedRun run = rig.resolve(bad);
        assertThat(run.problems()).isNotEmpty();
        assertThat(code(() -> rig.permit(run))).isEqualTo(Refusal.Code.PLAN_INVALID);
    }

    static Refusal.Code code(Runnable r) {
        try {
            r.run();
        } catch (GeneratorRefusedException e) {
            return e.refusal().code();
        }
        throw new AssertionError("expected a refusal");
    }
}
