package ai.surgeone.altalm.bff.generator.run;

import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorProperties;
import ai.surgeone.altalm.bff.generator.GeneratorRefusedException;
import ai.surgeone.altalm.bff.generator.GeneratorWriter;
import ai.surgeone.altalm.bff.generator.ProjectContext;
import ai.surgeone.altalm.bff.generator.Refusal;
import ai.surgeone.altalm.bff.generator.RowOutcome;
import ai.surgeone.altalm.bff.generator.WritePermit;
import ai.surgeone.altalm.bff.generator.plan.FieldValue;
import ai.surgeone.altalm.bff.generator.plan.GenNode;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.PlanResolver;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;
import java.time.Clock;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Executes a previewed, permitted run one row at a time (data-generator-spec §3, build plan S3).
 *
 * <h2>The row loop</h2>
 * For each node, in the resolved (topological) order:
 * <ol>
 *   <li>every dependency must already have a settled id, or the row is not sent (BLOCKED);</li>
 *   <li>each {@link FieldValue.Ref} becomes the referenced node's settled id, each
 *       {@link FieldValue.Root} the context's root id — so a child is only ever sent pointing at a
 *       row that exists;</li>
 *   <li>an {@link ManifestLine.Intent} line is appended and forced to disk;</li>
 *   <li>exactly one write is sent, through {@link GeneratorWriter} — one entity per request
 *       (probe 29: there is no bulk write);</li>
 *   <li>a {@link ManifestLine.Settled} line is appended and forced to disk;</li>
 *   <li>a row that is not {@link RowOutcome#settled() settled} appends {@link ManifestLine.Halted}
 *       and the run stops: <strong>no later row is sent</strong>. There is no automatic retry — an
 *       unresolved 5xx may have committed, and read-after-write visibility is UNVERIFIED, so an
 *       immediate "verified absent, send again" could duplicate the row.</li>
 * </ol>
 *
 * <p>A coverage row answers 5xx and commits on this deployment, every time (probes 38/39). The write
 * path verifies it by identity and reports UNKNOWN with a verified id — {@link
 * RowOutcome.Kind#VERIFIED_UNKNOWN}, which settles. That is the normal path, not a halt.
 *
 * <h2>Resume</h2>
 * Resume re-opens the manifest <em>for the project it is given</em> (PROJECT_MISMATCH otherwise, before
 * any ALM call), requires the permit's digest to equal the header's (PLAN_CHANGED otherwise), skips
 * every row that already has a settled id, and for every row that was <em>attempted</em> — it has an
 * Intent line but no settled id — <strong>finds it by identity before sending anything</strong>. A hit
 * is recorded as RECOVERED; a miss is sent exactly once; two matches, or a find that cannot be
 * answered, halt rather than guess.
 *
 * <p>Rows with no Intent line are not looked up: the Intent is durable before the write is sent, so a
 * row without one was never sent. ⚠️ That is a deliberate narrowing of the build plan, which looked
 * up every unsettled row — it saves one read per never-attempted row, and rests only on the
 * write-ahead ordering {@link Manifest#append} guarantees.
 *
 * <h2>One run at a time</h2>
 * A second execute or resume while one is in progress is refused RUN_IN_PROGRESS: the BFF has one
 * shared API key and a session pool shared with the UI, and concurrent writes into one tree are
 * UNVERIFIED (spec §3).
 *
 * <h2>Stopping</h2>
 * {@link #requestStop()} makes the loop halt <em>between</em> rows — after the row in flight has
 * settled and been logged — appending a STOPPED Halted line, so the run is resumable. It never cuts a
 * write off mid-request, which would leave an Intent with no Settled line and force a lookup on
 * resume. Once asked, this executor starts nothing more: it is asked only at shutdown.
 *
 * <p>Not a Spring bean: {@code GeneratorService} builds the one instance the application uses, from
 * the {@link GeneratorWriter} it holds itself (see its javadoc for why that field must be there).
 */
public class GeneratorExecutor {

    private final GeneratorWriter writer;
    private final ManifestStore store;
    private final GeneratorProperties props;
    private final Clock clock;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final AtomicBoolean stopping = new AtomicBoolean();

    public GeneratorExecutor(GeneratorWriter writer, ManifestStore store, GeneratorProperties props) {
        this(writer, store, props, Clock.systemUTC());
    }

    /** With an explicit clock — for timing in tests. The clock never influences what is written. */
    public GeneratorExecutor(GeneratorWriter writer, ManifestStore store, GeneratorProperties props,
                             Clock clock) {
        this.writer = writer;
        this.store = store;
        this.props = props;
        this.clock = clock;
    }

    /** Whether a run is executing right now. */
    public boolean running() {
        return busy.get();
    }

    /**
     * Asks the run in progress to halt after its current row settles, and refuses every later
     * execute or resume. For shutdown only.
     */
    public void requestStop() {
        stopping.set(true);
    }

    /**
     * Starts a run: creates its manifest, then walks every row.
     *
     * @param plan     the plan the run was resolved from — recorded in the header (without its domain
     *                 and project) so resume can re-resolve it
     * @param run      the run as resolved for the preview the permit was minted from
     * @param listener told after every row; an exception it throws is ignored, because a progress
     *                 display failing must not stop a write loop part-way
     * @throws GeneratorRefusedException RUN_IN_PROGRESS, PROJECT_MISMATCH, PLAN_CHANGED or RUN_EXISTS —
     *                                   every one of them before the manifest exists or anything is
     *                                   sent
     */
    public RunProgress execute(WritePermit permit, GenerationPlan plan, ResolvedRun run,
                               ProjectContext context, Consumer<RunProgress> listener) {
        acquire();
        try {
            requireConsistent(permit, run, context);
            // The header records the plan so a resume can re-resolve it — so prove now, while it is
            // cheap (pure, no I/O), that the plan really does re-resolve to this run. Otherwise a
            // mismatched plan would only surface as PLAN_CHANGED on the resume that needed it.
            if (plan == null || plan.seed() == null || plan.seed() != run.seed()
                    || !new PlanResolver(props.getPrefix()).resolve(plan, context, run.runId(), run.seed())
                            .digest().equals(run.digest())) {
                throw new GeneratorRefusedException(Refusal.Code.PLAN_CHANGED,
                        "the plan handed in does not re-resolve to the run the permit was minted for");
            }
            ManifestLine.Header header = new ManifestLine.Header(ManifestLine.VERSION, run.runId(),
                    run.seed(), run.digest(), permit.project().pseudonym(), props.getPrefix(),
                    plan.counts(), plan.density(), plan.options().testSubtypeId(),
                    plan.options().containerTypeId(), plan.options().defectLookupFields(), run.dateAnchor(),
                    run.nodes().size(), clock.instant());
            try (Manifest manifest = store.create(header)) {
                return loop(permit, run, context, manifest, Map.of(), Set.of(), listener);
            }
        } finally {
            busy.set(false);
        }
    }

    /**
     * Continues a halted or interrupted run.
     *
     * @param run the run re-resolved from the manifest header's plan, against freshly loaded metadata;
     *            the permit was minted for its preview with the header's digest as the approved one
     * @throws GeneratorRefusedException RUN_IN_PROGRESS; PLAN_INVALID when the run has no manifest;
     *                                   PROJECT_MISMATCH before any ALM call; PLAN_CHANGED when the
     *                                   re-resolved run is not the one the manifest records
     */
    public RunProgress resume(WritePermit permit, ResolvedRun run, ProjectContext context,
                              Consumer<RunProgress> listener) {
        acquire();
        try (Manifest manifest = store.openFor(permit.project(), permit.runId())) {
            ManifestLine.Header header = manifest.header();
            if (!header.digest().equals(permit.digest()) || !header.digest().equals(run.digest())) {
                throw new GeneratorRefusedException(Refusal.Code.PLAN_CHANGED,
                        "run " + header.runId() + " re-resolves to a different digest than its manifest "
                                + "records — the project's customization, the seed or the prefix changed");
            }
            requireConsistent(permit, run, context);
            Map<String, ManifestLine.Settled> settled = manifest.settledRows();
            if (manifest.finished()) {
                Map<String, String> ids = new LinkedHashMap<>();
                settled.forEach((k, s) -> ids.put(k, s.id()));
                return new RunProgress(run.runId(), RunProgress.State.FINISHED, ids.size(),
                        run.nodes().size(), null, Optional.empty(), ids, Throughput.none());
            }
            manifest.append(new ManifestLine.Resumed(clock.instant()));
            return loop(permit, run, context, manifest, settled, manifest.attemptedKeys(), listener);
        } finally {
            busy.set(false);
        }
    }

    // ==========================================================================================

    private void acquire() {
        if (!busy.compareAndSet(false, true)) {
            throw new GeneratorRefusedException(Refusal.Code.RUN_IN_PROGRESS,
                    "a generator run is already in progress on this BFF — one at a time");
        }
        if (stopping.get()) {
            busy.set(false);
            throw new GeneratorRefusedException(Refusal.Code.RUN_IN_PROGRESS,
                    "the BFF is shutting down; resume the run once it is back");
        }
    }

    private static void requireConsistent(WritePermit permit, ResolvedRun run, ProjectContext context) {
        Objects.requireNonNull(permit, "permit");
        if (!permit.project().equals(context.project())) {
            throw new GeneratorRefusedException(Refusal.Code.PROJECT_MISMATCH,
                    "the permit is for " + permit.project().pseudonym() + " but the context was loaded for "
                            + context.project().pseudonym());
        }
        if (!permit.runId().equals(run.runId()) || !permit.digest().equals(run.digest())) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_CHANGED,
                    "the permit was minted for a different run or digest than the one handed in");
        }
    }

    private RunProgress loop(WritePermit permit, ResolvedRun run, ProjectContext context,
                             Manifest manifest, Map<String, ManifestLine.Settled> settled,
                             Set<String> attempted, Consumer<RunProgress> listener) {
        List<GenNode> nodes = run.nodes();
        Map<String, GenEntity> entityOf = new HashMap<>();
        nodes.forEach(n -> entityOf.put(n.key(), n.entity()));
        // The type each planned test is created with, so an instance of it needs no read to choose its own.
        Map<String, String> testTypeOf = new HashMap<>();
        nodes.stream().filter(n -> n.entity() == GenEntity.TEST)
                .forEach(n -> {
                    if (n.single("subtype-id") instanceof FieldValue.Literal l) {
                        testTypeOf.put(n.key(), l.value());
                    }
                });
        Map<String, String> ids = new LinkedHashMap<>();
        for (GenNode n : nodes) {
            ManifestLine.Settled s = settled.get(n.key());
            if (s != null) {
                ids.put(n.key(), s.id());
            }
        }
        Set<String> needsLookup = new LinkedHashSet<>(attempted);
        needsLookup.removeAll(ids.keySet());
        Throughput.Meter meter = new Throughput.Meter(clock.millis());

        for (int i = 0; i < nodes.size(); i++) {
            GenNode node = nodes.get(i);
            int seq = i + 1;
            String key = node.key();
            String collection = node.entity().collection();
            if (ids.containsKey(key)) {
                continue;
            }
            // ⚠️ The flag is CLEARED before the Halted line is written and restored after: a
            // FileChannel is interruptible, and writing to it from an interrupted thread closes it
            // and throws, which would lose the very line that says the run stopped cleanly.
            boolean interrupted = Thread.interrupted();
            if (interrupted || stopping.get()) {
                try {
                    return halt(run, manifest, ids, meter, key, RowOutcome.Kind.STOPPED, "altalm.stopped",
                            "the run was asked to stop; this row was not sent");
                } finally {
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            }

            Body body;
            try {
                for (String dep : node.dependsOn()) {
                    if (!ids.containsKey(dep)) {
                        throw new Unresolvable("depends on " + dep + ", which has no settled id");
                    }
                }
                body = substitute(node, ids, context);
            } catch (Unresolvable e) {
                return halt(run, manifest, ids, meter, key, RowOutcome.Kind.BLOCKED, "altalm.blocked",
                        e.getMessage());
            }

            if (needsLookup.contains(key)) {
                long t0 = clock.millis();
                GeneratorWriter.Lookup found = writer.find(permit, node.entity(), body.identity());
                long elapsed = clock.millis() - t0;
                switch (found.state()) {
                    case FOUND -> {
                        if (node.entity() == GenEntity.MEMO_IMAGE) {
                            // P6: the picture was filed; its description PUT is idempotent, so it is sent again.
                            RowOutcome d = writer.memoImageDescription(permit, body.fields().get("defect-id").getFirst(),
                                    found.id(), body.fields().get("description").getFirst());
                            if (!d.settled()) {
                                return halt(run, manifest, ids, meter, key, d.kind(), d.errorId(),
                                        "recovered picture " + found.id() + ", but its description was not "
                                                + "stored: " + d.detail());
                            }
                        }
                        if (node.entity() == GenEntity.RUN) {
                            // S2: the earlier attempt started this run, but its verdict may not have stored.
                            // A run's status write is idempotent, so it is simply sent again.
                            RowOutcome v = writer.runVerdict(permit, found.id(), verdictOf(body));
                            if (!v.settled()) {
                                return halt(run, manifest, ids, meter, key, v.kind(), v.errorId(),
                                        "recovered run " + found.id() + ", but its verdict was not stored: "
                                                + v.detail());
                            }
                        }
                        manifest.append(new ManifestLine.Settled(seq, key, collection,
                                RowOutcome.Kind.RECOVERED, found.id(), null, false, false, "",
                                elapsed, 1, clock.instant()));
                        ids.put(key, found.id());
                        meter.row(elapsed, 1, false, false);
                        tell(listener, progress(run, RunProgress.State.RUNNING, ids, key, null, meter));
                        continue;
                    }
                    case ABSENT -> {
                        // Not there: the earlier attempt never committed. Send it, exactly once.
                    }
                    case AMBIGUOUS -> {
                        return halt(run, manifest, ids, meter, key, RowOutcome.Kind.LOOKUP_AMBIGUOUS,
                                "altalm.lookup-ambiguous", found.detail()
                                        + " — sending again would make another; inspect them first");
                    }
                    case FAILED -> {
                        return halt(run, manifest, ids, meter, key, RowOutcome.Kind.LOOKUP_FAILED,
                                "altalm.lookup-failed", "could not check whether an earlier attempt "
                                        + "committed: " + found.detail());
                    }
                }
            }

            manifest.append(new ManifestLine.Intent(seq, key, collection, clock.instant()));
            long t0 = clock.millis();
            RowOutcome outcome = send(permit, node, body, context, entityOf, testTypeOf);
            long elapsed = clock.millis() - t0;
            manifest.append(new ManifestLine.Settled(seq, key, collection, outcome.kind(), outcome.id(),
                    outcome.outcome(), outcome.verified(), outcome.retried(), outcome.errorId(), elapsed,
                    outcome.requests(), clock.instant()));
            meter.row(elapsed, outcome.requests(),
                    outcome.kind() == RowOutcome.Kind.VERIFIED_UNKNOWN, outcome.retried());

            if (!outcome.settled()) {
                return halt(run, manifest, ids, meter, key, outcome.kind(), outcome.errorId(),
                        outcome.detail());
            }
            ids.put(key, outcome.id());
            tell(listener, progress(run, RunProgress.State.RUNNING, ids, key, null, meter));
        }

        manifest.append(new ManifestLine.Finished(clock.instant()));
        RunProgress done = progress(run, RunProgress.State.FINISHED, ids,
                nodes.isEmpty() ? null : nodes.getLast().key(), null, meter);
        tell(listener, done);
        return done;
    }

    private static String verdictOf(Body body) {
        List<String> status = body.fields().get("status");
        return status == null || status.isEmpty() ? GeneratorWriter.RUN_STARTED : status.getFirst();
    }

    /** The one write a row gets: a create for a named row, a link through its shape otherwise. */
    private RowOutcome send(WritePermit permit, GenNode node, Body body, ProjectContext context,
                            Map<String, GenEntity> entityOf, Map<String, String> testTypeOf) {
        switch (node.entity()) {
            case TEST_INSTANCE -> {
                // P4b: the instance's subtype is derived from its test's (InstanceService). The test is this
                // run's, so its type is the plan's literal - no read. A test the plan did not type reads it.
                FieldValue test = node.single("test-id");
                String testType = test instanceof FieldValue.Ref r ? testTypeOf.get(r.nodeKey()) : null;
                return writer.createInstance(permit, body.fields().get("cycle-id").getFirst(),
                        body.fields().get("test-id").getFirst(), testType);
            }
            // P6: an attached picture is an upload, then its defect's description pointing at it.
            case MEMO_IMAGE -> {
                return writer.attachMemoImage(permit, body.fields().get("defect-id").getFirst(),
                        body.fields().get("name").getFirst(), Long.parseLong(body.fields().get("seed").getFirst()),
                        body.fields().get("description").getFirst());
            }
            // S2: a run is started on its instance, never created (probe 49).
            case RUN -> {
                return writer.startRun(permit, body.fields().get("testcycl-id").getFirst(), verdictOf(body));
            }
            default -> {
                // every other entity is written by its kind, below
            }
        }
        if (node.entity().named()) {
            return writer.create(permit, node.entity(), body.fields(), body.identity());
        }
        if (node.entity().kind() == GenEntity.Kind.VALUE) {
            return writer.createValue(permit, node.entity(), body.fields(), body.identity());
        }
        // A link collection may have several shapes — defect-links has one per far-end kind (S7) —
        // so the shape is the one, and only one, the row's own fields match.
        List<TabDto.Link> fitting = context.linkShapes().values().stream()
                .filter(l -> l.collection().equals(node.entity().collection()))
                .filter(l -> matchesShape(body.fields(), l))
                .toList();
        TabDto.Link shape = fitting.size() == 1 ? fitting.getFirst() : null;
        if (shape == null) {
            return new RowOutcome(RowOutcome.Kind.NOT_SENT, null, null, false, false,
                    "altalm.no-link-shape", "the planned row does not match a link shape this "
                    + "project's metadata offers for " + node.entity().collection(), 0);
        }
        return writer.link(permit, shape,
                entityOfRef(node.single(shape.ownerField()), entityOf),
                body.fields().get(shape.ownerField()).getFirst(),
                entityOfRef(node.single(shape.targetField()), entityOf),
                body.fields().get(shape.targetField()).getFirst());
    }

    /**
     * The link path builds its body from the shape, not from the row, so the two must agree exactly —
     * owner, target and every fixed clause, and nothing else — or the manifest would describe a row
     * that was never the one sent.
     */
    private static boolean matchesShape(Map<String, List<String>> fields, TabDto.Link shape) {
        Set<String> expected = new LinkedHashSet<>();
        expected.add(shape.ownerField());
        expected.add(shape.targetField());
        expected.addAll(shape.fixed().keySet());
        if (!fields.keySet().equals(expected)) {
            return false;
        }
        for (Map.Entry<String, String> fixed : shape.fixed().entrySet()) {
            if (!List.of(fixed.getValue()).equals(fields.get(fixed.getKey()))) {
                return false;
            }
        }
        return fields.get(shape.ownerField()).size() == 1 && fields.get(shape.targetField()).size() == 1;
    }

    private static GenEntity entityOfRef(FieldValue v, Map<String, GenEntity> entityOf) {
        return v instanceof FieldValue.Ref r ? entityOf.get(r.nodeKey()) : null;
    }

    private record Body(Map<String, List<String>> fields, Map<String, String> identity) {
    }

    /** Thrown inside the loop for a row that cannot be sent yet; never escapes it. */
    private static final class Unresolvable extends RuntimeException {
        Unresolvable(String detail) {
            super(detail, null, false, false);
        }
    }

    private static Body substitute(GenNode node, Map<String, String> ids, ProjectContext context) {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        node.fields().forEach((name, values) ->
                fields.put(name, values.stream().map(v -> valueOf(v, ids, context)).toList()));
        Map<String, String> identity = new LinkedHashMap<>();
        node.identity().forEach((name, v) -> identity.put(name, valueOf(v, ids, context)));
        return new Body(fields, identity);
    }

    private static String valueOf(FieldValue v, Map<String, String> ids, ProjectContext context) {
        return switch (v) {
            case FieldValue.Literal l -> l.value();
            case FieldValue.Ref r -> {
                String id = ids.get(r.nodeKey());
                if (id == null) {
                    throw new Unresolvable("refers to " + r.nodeKey() + ", which has no settled id");
                }
                yield id;
            }
            case FieldValue.Root r -> {
                try {
                    yield context.rootId(r.collection());
                } catch (IllegalStateException e) {
                    throw new Unresolvable("no root id is loaded for " + r.collection());
                }
            }
        };
    }

    private RunProgress halt(ResolvedRun run, Manifest manifest, Map<String, String> ids,
                             Throughput.Meter meter, String key, RowOutcome.Kind kind, String errorId,
                             String detail) {
        ManifestLine.Halted halted = new ManifestLine.Halted(key, kind, errorId, detail, clock.instant());
        manifest.append(halted);
        return progress(run, RunProgress.State.HALTED, ids, key, halted, meter);
    }

    private RunProgress progress(ResolvedRun run, RunProgress.State state, Map<String, String> ids,
                                 String key, ManifestLine.Halted halt, Throughput.Meter meter) {
        return new RunProgress(run.runId(), state, ids.size(), run.nodes().size(), key,
                Optional.ofNullable(halt), ids, meter.at(clock.millis()));
    }

    private static void tell(Consumer<RunProgress> listener, RunProgress progress) {
        if (listener == null) {
            return;
        }
        try {
            listener.accept(progress);
        } catch (RuntimeException ignored) {
            // A progress display failing must not stop a write loop between an Intent and the next.
        }
    }
}
