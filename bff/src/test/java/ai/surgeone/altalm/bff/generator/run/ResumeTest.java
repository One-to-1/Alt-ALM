package ai.surgeone.altalm.bff.generator.run;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.generator.DryRunPreview;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.GeneratorGate;
import ai.surgeone.altalm.bff.generator.GeneratorWriter;
import ai.surgeone.altalm.bff.generator.PreviewRenderer;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import ai.surgeone.altalm.bff.generator.Refusal;
import ai.surgeone.altalm.bff.generator.RowOutcome;
import ai.surgeone.altalm.bff.generator.WritePermit;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static ai.surgeone.altalm.bff.generator.run.GeneratorExecutorTest.code;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Resume: find before re-sending, never guess. Scripted writer and a real manifest; no ALM.
 *
 * <p>A crash is simulated by the writer throwing an {@link Error} mid-call — nothing in the executor
 * catches one, so the manifest is left exactly as a killed process would leave it: an Intent line
 * with no Settled line after it.
 */
class ResumeTest {

    @TempDir
    Path dir;

    private static final GenerationPlan PLAN = ExecutorRig.plan(42L, 1, 2, 3, 1.0);

    /** Thrown by the writer to simulate the process dying mid-write. */
    private static final class Crash extends Error {
    }

    /** Executes until the {@code n}-th create call, which "crashes" after its Intent is on disk. */
    private static void crashAtCreate(ExecutorRig rig, ResolvedRun run, int n) {
        AtomicInteger calls = new AtomicInteger();
        when(rig.writer.create(any(), any(), anyMap(), anyMap())).thenAnswer(inv -> {
            if (calls.incrementAndGet() == n) {
                throw new Crash();
            }
            return rig.committed();
        });
        assertThatThrownBy(() -> rig.executor.execute(rig.permit(run), PLAN, run, rig.context, null))
                .isInstanceOf(Crash.class);
        assertThat(rig.executor.running()).isFalse();
        rig.sandboxBehaviour();
        clearInvocations(rig.writer);
    }

    private static GeneratorWriter.Lookup found(String id) {
        return new GeneratorWriter.Lookup(GeneratorWriter.Lookup.State.FOUND, id, "");
    }

    private static GeneratorWriter.Lookup absent() {
        return new GeneratorWriter.Lookup(GeneratorWriter.Lookup.State.ABSENT, null, "");
    }

    @Test
    @DisplayName("⚠️ crashed after an Intent, and the row IS there: RECOVERED, zero creates for it")
    void intentOnlyAndFound() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        crashAtCreate(rig, run, 3);
        String crashed = run.nodes().get(2).key();
        when(rig.writer.find(any(), any(), anyMap())).thenReturn(found("7777"));

        RunProgress done = rig.executor.resume(rig.permit(run), run, rig.context, null);

        assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
        assertThat(done.ids()).containsEntry(crashed, "7777");
        // Looked up exactly once — only the attempted row, never rows that had no Intent.
        verify(rig.writer, times(1)).find(any(), eq(run.nodes().get(2).entity()), anyMap());
        long namedAfter = run.nodes().subList(3, run.nodes().size()).stream().filter(n -> n.entity().named()).count();
        verify(rig.writer, times((int) namedAfter)).create(any(), any(), anyMap(), anyMap());

        List<ManifestLine> lines = rig.manifestLines();
        assertThat(lines).filteredOn(l -> l instanceof ManifestLine.Resumed).hasSize(1);
        assertThat(lines).filteredOn(l -> l instanceof ManifestLine.Settled s && s.key().equals(crashed))
                .singleElement().satisfies(l -> {
                    ManifestLine.Settled s = (ManifestLine.Settled) l;
                    assertThat(s.kind()).isEqualTo(RowOutcome.Kind.RECOVERED);
                    assertThat(s.id()).isEqualTo("7777");
                });
        // Rows settled before the crash were skipped, not re-sent: one Intent each in the whole file.
        for (int i = 0; i < 2; i++) {
            String key = run.nodes().get(i).key();
            assertThat(lines).filteredOn(l -> l instanceof ManifestLine.Intent in && in.key().equals(key)).hasSize(1);
        }
    }

    @Test
    @DisplayName("P4b S2: a run whose verdict did not store is recovered by its instance, its verdict sent again - "
            + "never a second start")
    void runVerdictResentOnResume() {
        ProjectContext s = GeneratorFixtures.sandboxContext();
        Map<String, String> roots = new java.util.HashMap<>(s.rootIds());
        roots.put(ProjectContext.TEST_SET_FOLDERS, "0");
        ProjectContext ctx = ProjectContext.of(s.project(), roots, s.requirementTypes(), s.testTypes(), s.lists(),
                s.linkShapes(), s.unverified(), s.users(), s.defectLookups());
        ExecutorRig rig = new ExecutorRig(dir, ctx);
        GenerationPlan plan = new GenerationPlan("DOM", "SANDBOX", 42L,
                new GenerationPlan.Counts(1, 2, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 2, 1),
                new GenerationPlan.Density(0), new GenerationPlan.Options("MANUAL", ExecutorRig.ANCHOR));
        ResolvedRun run = rig.resolve(plan);
        String firstRun = ExecutorRig.keys(run, GenEntity.RUN).getFirst();
        String verdict = ((ai.surgeone.altalm.bff.generator.plan.FieldValue.Literal) run.nodes().stream()
                .filter(n -> n.key().equals(firstRun)).findFirst().orElseThrow().single("status")).value();
        when(rig.writer.createInstance(any(), anyString(), anyString(), any())).thenAnswer(inv -> rig.committed());
        when(rig.writer.startRun(any(), anyString(), anyString()))
                .thenReturn(new RowOutcome(RowOutcome.Kind.UNRESOLVED_UNKNOWN, "40", "COMMITTED", false, false,
                        "x", "the run started (40) but its verdict was not stored", 4))
                .thenAnswer(inv -> rig.committed());

        assertThat(rig.executor.execute(rig.permit(run), plan, run, rig.context, null).state())
                .isEqualTo(RunProgress.State.HALTED);
        clearInvocations(rig.writer);
        when(rig.writer.find(any(), eq(GenEntity.RUN), anyMap())).thenReturn(found("40"));
        when(rig.writer.runVerdict(any(), eq("40"), anyString())).thenReturn(new RowOutcome(
                RowOutcome.Kind.COMMITTED, "40", "COMMITTED", false, false, "", "ok", 1));

        RunProgress done = rig.executor.resume(rig.permit(run), run, rig.context, null);

        assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
        assertThat(done.ids()).containsEntry(firstRun, "40");
        verify(rig.writer).runVerdict(any(), eq("40"), eq(verdict));
        // Only the second run is started; the first is never started again (each start is another run).
        verify(rig.writer, times(1)).startRun(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("crashed after an Intent, and the row is NOT there: sent exactly once more")
    void intentOnlyAndAbsent() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        crashAtCreate(rig, run, 3);
        when(rig.writer.find(any(), any(), anyMap())).thenReturn(absent());

        RunProgress done = rig.executor.resume(rig.permit(run), run, rig.context, null);

        assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
        long namedFromCrash = run.nodes().subList(2, run.nodes().size()).stream().filter(n -> n.entity().named()).count();
        verify(rig.writer, times((int) namedFromCrash)).create(any(), any(), anyMap(), anyMap());
        verify(rig.writer, times(1)).find(any(), any(), anyMap());
        String crashed = run.nodes().get(2).key();
        assertThat(rig.manifestLines()).filteredOn(l -> l instanceof ManifestLine.Intent in && in.key().equals(crashed))
                .hasSize(2);
    }

    @Test
    @DisplayName("a row whose Settled kind is MAY_HAVE_COMMITTED (or UNRESOLVED_UNKNOWN) is find-first too")
    void mayHaveCommittedIsFindFirst() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        AtomicInteger calls = new AtomicInteger();
        when(rig.writer.create(any(), any(), anyMap(), anyMap())).thenAnswer(inv ->
                calls.incrementAndGet() == 2 ? ExecutorRig.failing(RowOutcome.Kind.MAY_HAVE_COMMITTED) : rig.committed());
        assertThat(rig.executor.execute(rig.permit(run), PLAN, run, rig.context, null).state())
                .isEqualTo(RunProgress.State.HALTED);
        rig.sandboxBehaviour();
        clearInvocations(rig.writer);
        when(rig.writer.find(any(), any(), anyMap())).thenReturn(found("8888"));

        RunProgress done = rig.executor.resume(rig.permit(run), run, rig.context, null);

        assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
        assertThat(done.ids()).containsEntry(run.nodes().get(1).key(), "8888");
        verify(rig.writer, times(1)).find(any(), any(), anyMap());
    }

    @Test
    @DisplayName("two matches halt as LOOKUP_AMBIGUOUS, and a failed find as LOOKUP_FAILED — never a send")
    void ambiguousOrFailedHalts() {
        for (GeneratorWriter.Lookup.State state : List.of(GeneratorWriter.Lookup.State.AMBIGUOUS,
                GeneratorWriter.Lookup.State.FAILED)) {
            ExecutorRig rig = new ExecutorRig(dir.resolve(state.name()));
            ResolvedRun run = rig.resolve(PLAN);
            crashAtCreate(rig, run, 2);
            when(rig.writer.find(any(), any(), anyMap())).thenReturn(new GeneratorWriter.Lookup(state, null, "why"));

            RunProgress halted = rig.executor.resume(rig.permit(run), run, rig.context, null);

            assertThat(halted.state()).isEqualTo(RunProgress.State.HALTED);
            assertThat(halted.halt()).hasValueSatisfying(h -> {
                assertThat(h.key()).isEqualTo(run.nodes().get(1).key());
                assertThat(h.kind()).isEqualTo(state == GeneratorWriter.Lookup.State.AMBIGUOUS
                        ? RowOutcome.Kind.LOOKUP_AMBIGUOUS : RowOutcome.Kind.LOOKUP_FAILED);
            });
            verify(rig.writer, never()).create(any(), any(), anyMap(), anyMap());
            verify(rig.writer, never()).link(any(), any(), any(), anyString(), any(), anyString());
        }
    }

    @Test
    @DisplayName("⚠️ a different project is PROJECT_MISMATCH before any read")
    void differentProject() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        crashAtCreate(rig, run, 2);

        AlmProjectRef elsewhere = new AlmProjectRef("DOM", "ELSEWHERE");
        ProjectContext otherCtx = ExecutorRig.contextFor(elsewhere);
        GeneratorGate otherGate = GeneratorFixtures.gate(rig.props, elsewhere);
        ResolvedRun otherRun = rig.resolve(PLAN, otherCtx);
        WritePermit otherPermit = GeneratorFixtures.permit(otherGate, otherRun, otherCtx);

        assertThat(code(() -> rig.executor.resume(otherPermit, otherRun, otherCtx, null)))
                .isEqualTo(Refusal.Code.PROJECT_MISMATCH);
        assertThat(code(() -> rig.store.openFor(elsewhere, ExecutorRig.RUN_ID)))
                .isEqualTo(Refusal.Code.PROJECT_MISMATCH);
        verifyNoInteractions(rig.writer);
        assertThat(rig.executor.running()).isFalse();
    }

    @Test
    @DisplayName("a changed seed or metadata fingerprint is PLAN_CHANGED — at the gate and at the executor")
    void planChanged() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        crashAtCreate(rig, run, 2);
        String recorded;
        try (Manifest m = rig.store.openFor(rig.context.project(), ExecutorRig.RUN_ID)) {
            recorded = m.header().digest();
        }

        // Re-resolved with another seed.
        ResolvedRun reseeded = rig.resolve(ExecutorRig.plan(43L, 1, 2, 3, 1.0));
        DryRunPreview reseededPreview = new PreviewRenderer().render(reseeded, rig.context,
                GeneratorFixtures.validator(rig.context));
        assertThat(code(() -> rig.gate.permit(rig.context.project(), recorded, reseededPreview)))
                .isEqualTo(Refusal.Code.PLAN_CHANGED);

        // Re-resolved against changed customization (one test subtype fewer): same seed, new fingerprint.
        ProjectContext changed = GeneratorFixtures.sandboxContext(List.of(new AlmEntityType("MANUAL", "MANUAL")));
        ResolvedRun drifted = rig.resolve(PLAN, changed);
        assertThat(drifted.digest()).isNotEqualTo(recorded);
        DryRunPreview driftedPreview = new PreviewRenderer().render(drifted, changed,
                GeneratorFixtures.validator(changed));
        assertThat(code(() -> rig.gate.permit(changed.project(), recorded, driftedPreview)))
                .isEqualTo(Refusal.Code.PLAN_CHANGED);

        // And if a caller mints a permit for the drifted run's own digest, the executor refuses it.
        WritePermit forDrifted = GeneratorFixtures.permit(rig.gate, drifted, changed);
        assertThat(code(() -> rig.executor.resume(forDrifted, drifted, changed, null)))
                .isEqualTo(Refusal.Code.PLAN_CHANGED);
        verifyNoInteractions(rig.writer);
    }

    @Test
    @DisplayName("a finished run resumes to FINISHED with no calls at all")
    void finishedIsANoOp() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        rig.executor.execute(rig.permit(run), PLAN, run, rig.context, null);
        clearInvocations(rig.writer);
        int before = rig.manifestLines().size();

        RunProgress again = rig.executor.resume(rig.permit(run), run, rig.context, null);

        assertThat(again.state()).isEqualTo(RunProgress.State.FINISHED);
        assertThat(again.done()).isEqualTo(run.nodes().size());
        verifyNoInteractions(rig.writer);
        assertThat(rig.manifestLines()).hasSize(before);
    }

    @Test
    @DisplayName("the header carries the plan, so a resume re-resolves to the recorded digest")
    void headerReResolves() {
        ExecutorRig rig = new ExecutorRig(dir);
        ResolvedRun run = rig.resolve(PLAN);
        crashAtCreate(rig, run, 4);
        ManifestLine.Header header;
        try (Manifest m = rig.store.openFor(rig.context.project(), ExecutorRig.RUN_ID)) {
            header = m.header();
        }
        GenerationPlan replayed = header.planFor(rig.context.project());
        ResolvedRun again = rig.resolve(replayed);
        assertThat(again.digest()).isEqualTo(header.digest()).isEqualTo(run.digest());
        when(rig.writer.find(any(), any(), anyMap())).thenReturn(absent());

        RunProgress done = rig.executor.resume(GeneratorFixtures.permit(rig.gate, again, rig.context), again,
                rig.context, null);
        assertThat(done.state()).isEqualTo(RunProgress.State.FINISHED);
        assertThat(done.ids()).hasSize(run.nodes().size());
        assertThat(ExecutorRig.keys(again, GenEntity.REQ_COVERAGE)).isNotEmpty();
        assertThat(Map.copyOf(done.ids())).doesNotContainValue(null);
    }
}
