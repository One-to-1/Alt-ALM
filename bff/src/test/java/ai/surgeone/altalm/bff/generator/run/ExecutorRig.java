package ai.surgeone.altalm.bff.generator.run;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.GeneratorGate;
import ai.surgeone.altalm.bff.generator.GeneratorProperties;
import ai.surgeone.altalm.bff.generator.GeneratorWriter;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import ai.surgeone.altalm.bff.generator.RowOutcome;
import ai.surgeone.altalm.bff.generator.WritePermit;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.PlanResolver;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An executor over a scripted writer, a real manifest store in a temp dir, a real gate, and the
 * masked sandbox context. No ALM.
 *
 * <p>By default the writer behaves as the sandbox does: a named create COMMITs with a fresh id, and a
 * coverage link answers UNKNOWN with a verified id (probes 38/39). Every call records the manifest's
 * last line at the moment of the call, so a test can assert the Intent was on disk first.
 */
final class ExecutorRig {

    static final LocalDate ANCHOR = LocalDate.of(2026, 1, 1);
    static final String RUN_ID = "000000";

    final Path dir;
    final GeneratorProperties props;
    final GeneratorGate gate;
    final GeneratorWriter writer = mock(GeneratorWriter.class);
    final ManifestStore store;
    final GeneratorExecutor executor;
    final ProjectContext context;

    /** The manifest's last line type at each writer call, in call order. */
    final List<String> lastLineAtCall = new ArrayList<>();
    private final AtomicInteger nextId = new AtomicInteger(1000);

    ExecutorRig(Path dir) {
        this(dir, GeneratorFixtures.sandboxContext());
    }

    ExecutorRig(Path dir, ProjectContext context) {
        this.dir = dir;
        this.context = context;
        this.props = GeneratorFixtures.executingProperties(dir.resolve("runs"));
        this.gate = GeneratorFixtures.gate(props, context.project());
        this.store = new ManifestStore(props);
        this.executor = new GeneratorExecutor(writer, store, props, new StepClock());
        sandboxBehaviour();
    }

    /** Named rows commit with a fresh id; coverage answers UNKNOWN verified (probes 38/39). */
    void sandboxBehaviour() {
        when(writer.create(any(), any(), anyMap(), anyMap())).thenAnswer(inv -> {
            noteLastLine();
            return committed();
        });
        when(writer.createValue(any(), any(), anyMap(), anyMap())).thenAnswer(inv -> {
            noteLastLine();
            return committed();
        });
        when(writer.link(any(), any(TabDto.Link.class), any(), anyString(), any(), anyString()))
                .thenAnswer(inv -> {
                    noteLastLine();
                    return verifiedUnknown();
                });
    }

    RowOutcome committed() {
        return new RowOutcome(RowOutcome.Kind.COMMITTED, Integer.toString(nextId.getAndIncrement()),
                "COMMITTED", false, false, "", "committed", 1);
    }

    RowOutcome verifiedUnknown() {
        return new RowOutcome(RowOutcome.Kind.VERIFIED_UNKNOWN, Integer.toString(nextId.getAndIncrement()),
                "UNKNOWN", true, false, "qccore.general-error", "verified", 2);
    }

    static RowOutcome failing(RowOutcome.Kind kind) {
        return new RowOutcome(kind, null, kind == RowOutcome.Kind.REJECTED ? "REJECTED" : null, false,
                false, "x.code", "it did not settle", 1);
    }

    static GenerationPlan plan(long seed, int folders, int perFolder, int reqs, double density) {
        return GeneratorFixtures.plan(seed, folders, perFolder, reqs, density, "MANUAL", ANCHOR);
    }

    ResolvedRun resolve(GenerationPlan plan) {
        return resolve(plan, context);
    }

    ResolvedRun resolve(GenerationPlan plan, ProjectContext ctx) {
        return new PlanResolver(props.getPrefix()).resolve(plan, ctx, RUN_ID, plan.seed());
    }

    WritePermit permit(ResolvedRun run) {
        return GeneratorFixtures.permit(gate, run, context);
    }

    Path manifestFile() {
        return store.directory().resolve(RUN_ID + ".jsonl");
    }

    List<ManifestLine> manifestLines() {
        try (Manifest m = store.open(RUN_ID).orElseThrow()) {
            return m.lines();
        }
    }

    /** The node keys of a run, by entity. */
    static List<String> keys(ResolvedRun run, GenEntity entity) {
        return run.nodes().stream().filter(n -> n.entity() == entity).map(n -> n.key()).toList();
    }

    private void noteLastLine() {
        try {
            List<String> lines = Files.exists(manifestFile()) ? Files.readAllLines(manifestFile()) : List.of();
            lastLineAtCall.add(lines.isEmpty() ? "none" : typeOf(lines.getLast()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String typeOf(String json) {
        int i = json.indexOf("\"type\":\"");
        return i < 0 ? "?" : json.substring(i + 8, json.indexOf('"', i + 8));
    }

    /** A context identical to the sandbox's but for another project — its fingerprint differs. */
    static ProjectContext contextFor(AlmProjectRef project) {
        ProjectContext s = GeneratorFixtures.sandboxContext();
        return ProjectContext.of(project, s.rootIds(), s.requirementTypes(), s.testTypes(), s.lists(),
                Map.copyOf(s.linkShapes()), s.unverified());
    }

    /** A clock that moves 5 ms every time it is read, so latencies are deterministic and non-zero. */
    static final class StepClock extends Clock {
        private long ms = Instant.parse("2026-11-30T10:00:00Z").toEpochMilli();

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public synchronized Instant instant() {
            ms += 5;
            return Instant.ofEpochMilli(ms);
        }
    }
}
