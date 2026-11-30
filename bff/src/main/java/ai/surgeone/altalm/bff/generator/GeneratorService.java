package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import ai.surgeone.altalm.bff.generator.cleanup.CleanupPreview;
import ai.surgeone.altalm.bff.generator.cleanup.CleanupResult;
import ai.surgeone.altalm.bff.generator.cleanup.GeneratorCleaner;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.PlanResolver;
import ai.surgeone.altalm.bff.generator.plan.ProvenanceNames;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;
import ai.surgeone.altalm.bff.generator.run.GeneratorExecutor;
import ai.surgeone.altalm.bff.generator.run.Manifest;
import ai.surgeone.altalm.bff.generator.run.ManifestLine;
import ai.surgeone.altalm.bff.generator.run.ManifestStore;
import ai.surgeone.altalm.bff.generator.run.RunProgress;
import ai.surgeone.altalm.bff.generator.run.Throughput;
import jakarta.annotation.PreDestroy;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * The generator behind the HTTP API (P4a S5): preview, start, status, resume and cleanup, with the
 * same gates the engine has and one more rule — <strong>every refusal is synchronous</strong>.
 * {@link #start} and {@link #resume} run every gate, load the project, re-render the preview and mint
 * the permit on the caller's thread, and only then hand the row loop to the background. So a refused
 * run is the HTTP response, never a background failure somebody has to poll to discover.
 *
 * <h2>One job at a time</h2>
 * One slot, shared by runs, resumes and cleanup executions: the BFF has one API key and one session
 * pool shared with every office user, and concurrent writes into one tree are UNVERIFIED (spec §3).
 * Runs execute on a single background thread. A cleanup executes on the request thread, holding the
 * slot. A cleanup <em>preview</em> of the run that holds the slot is refused too — replaying it would
 * open the manifest the run is appending to.
 *
 * <h2>Status survives a restart</h2>
 * Progress is kept in memory while this BFF runs, and read back from the manifest otherwise. A
 * manifest with neither a Finished nor a Halted line, and no live task, is INTERRUPTED: the BFF
 * stopped mid-run (a crash, or a shutdown that outlasted its grace period). It is resumable.
 *
 * <h2>Why {@link #writer} is a field</h2>
 * {@code ApiIsReadOnlyTest} proves every write route can reach the BFF's one write client by walking
 * <em>declared field types</em> to depth 3: controller → this → {@link GeneratorWriter} →
 * {@code RecordService} → the write client. (Not named here: {@code GeneratorIsGatedTest} refuses
 * the class name anywhere in this package.) The executor and the cleaner each hold the writer
 * one level deeper, out of the walk's reach. So this class builds the application's one
 * {@link GeneratorExecutor} from a writer it holds itself, and the field is what makes the route
 * visible — wrapping the writer one level deeper fails that test, loudly, which is the guard working.
 */
@Service
public class GeneratorService {

    private static final Logger LOG = LoggerFactory.getLogger(GeneratorService.class);

    /** Run ids as {@link ProvenanceNames#newRunId} mints them. Anything else is a 400, not a lookup. */
    private static final Pattern RUN_ID = Pattern.compile("^[0-9a-f]{6}$");

    /** How long shutdown waits for the row in flight to settle before interrupting it. */
    static final long STOP_GRACE_SECONDS = 90;

    public enum CleanupMode { REPLAY, SWEEP }

    /**
     * What the generator will do for one project, for the UI to decide what to offer.
     *
     * @param refusal why not, when {@code executable} is false; null otherwise
     */
    public record Config(AlmProjectRef project, boolean plannable, boolean executable, Refusal refusal,
                         String prefix, int maxRowsPerRun) {
    }

    /**
     * A dry-run preview, with the plan as stamped: the seed it drew (when none was given) and the date
     * anchor. Starting the run needs <em>this</em> plan back, unchanged, with the preview's run id and
     * digest.
     */
    public record Previewed(AlmProjectRef project, GenerationPlan plan, DryRunPreview preview) {
    }

    /** A cleanup preview, and what executing it did ({@code result} null when it was a preview only). */
    public record Cleanup(CleanupPreview preview, CleanupResult result) {
    }

    /** No run by that id on this BFF — no manifest and nothing in memory. */
    public static final class NoSuchRunException extends RuntimeException {
        public NoSuchRunException(String runId) {
            super("run " + runId + " is not known to this BFF");
        }
    }

    private final GeneratorGate gate;
    private final GeneratorWriter writer;
    private final ProjectContextLoader contexts;
    private final AlmWriteValidator validator;
    private final ManifestStore manifests;
    private final GeneratorCleaner cleaner;
    private final GeneratorExecutor executor;
    private final PreviewRenderer previews = new PreviewRenderer();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final ExecutorService worker;

    private final Object slotLock = new Object();
    /** The run id holding the one job slot, or null. Guarded by {@link #slotLock}. */
    private String active;
    /** The latest progress of every run started or resumed in this BFF's lifetime. */
    private final Map<String, RunProgress> progress = new ConcurrentHashMap<>();
    /** Runs whose background task threw — with a pseudonymous one-line reason. */
    private final Map<String, String> failures = new ConcurrentHashMap<>();

    @Autowired
    public GeneratorService(GeneratorGate gate, GeneratorWriter writer, ProjectContextLoader contexts,
                            AlmWriteValidator validator, ManifestStore manifests, GeneratorCleaner cleaner) {
        this(gate, writer, contexts, validator, manifests, cleaner, Clock.systemUTC());
    }

    GeneratorService(GeneratorGate gate, GeneratorWriter writer, ProjectContextLoader contexts,
                     AlmWriteValidator validator, ManifestStore manifests, GeneratorCleaner cleaner,
                     Clock clock) {
        this.gate = gate;
        this.writer = writer;
        this.contexts = contexts;
        this.validator = validator;
        this.manifests = manifests;
        this.cleaner = cleaner;
        this.clock = clock;
        this.executor = new GeneratorExecutor(this.writer, manifests, gate.properties(), clock);
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "alt-alm-generator");
            t.setDaemon(false);
            return t;
        });
    }

    // ---- config and preview: no writes --------------------------------------------------------

    /** What the UI may offer for {@code project}. Makes no ALM call. */
    public Config config(AlmProjectRef project) {
        boolean plannable = false;
        boolean executable = false;
        Refusal refusal = null;
        try {
            gate.requirePlannable(project);
            plannable = true;
            gate.requireRunnable(project);
            executable = true;
        } catch (GeneratorRefusedException e) {
            refusal = e.refusal();
        }
        return new Config(project, plannable, executable, refusal, gate.properties().getPrefix(),
                gate.properties().getMaxRowsPerRun());
    }

    /**
     * A dry run: gates 1–3 and plan validation first, with zero ALM requests on refusal; then the
     * project's metadata is loaded (GETs only), a fresh run id is minted, and the run is resolved and
     * rendered. Assigns a seed when the plan has none, and stamps today (UTC) as the date anchor when
     * the plan has none — both echoed in {@link Previewed#plan()}.
     */
    public Previewed preview(GenerationPlan plan) {
        AlmProjectRef project = projectOf(plan);
        gate.requirePlannable(project);
        gate.checkPlan(plan);
        GenerationPlan stamped = plan.withAssignedSeed(random);
        if (stamped.options().dateAnchor() == null) {
            stamped = stamped.withDateAnchor(LocalDate.now(clock));
        }
        ProjectContext context = contexts.load(project);
        String runId = ProvenanceNames.newRunId(random);
        ResolvedRun run = resolver().resolve(stamped, context, runId, stamped.seed());
        return new Previewed(project, stamped, previews.render(run, context, validator));
    }

    // ---- runs ---------------------------------------------------------------------------------

    /**
     * Starts a previewed run in the background, after every check has passed on this thread.
     *
     * @param plan            the plan exactly as the preview echoed it (seed and date anchor included)
     * @param runId           the preview's run id
     * @param previewedDigest the preview's digest
     * @return the run id, once the run is queued
     * @throws GeneratorRefusedException any gate, MISSING_SEED, PLAN_INVALID, RUN_IN_PROGRESS,
     *                                   RUN_EXISTS, PLAN_CHANGED, METADATA_UNAVAILABLE or
     *                                   ROOT_UNRESOLVED — every one before anything is written
     */
    public String start(GenerationPlan plan, String runId, String previewedDigest) {
        AlmProjectRef project = projectOf(plan);
        gate.requireRunnable(project);
        gate.checkPlan(plan);
        long seed = gate.requireSeed(plan);
        requireRunId(runId);
        if (plan.options().dateAnchor() == null) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID,
                    "the plan has no date anchor — start the plan exactly as the preview echoed it");
        }
        claim(runId);
        try {
            Optional<Manifest> existing = manifests.snapshot(runId);
            if (existing.isPresent()) {
                throw new GeneratorRefusedException(Refusal.Code.RUN_EXISTS,
                        "run " + runId + " already has a manifest — preview again for a new run id");
            }
            ProjectContext context = contexts.load(project);
            ResolvedRun run = resolver().resolve(plan, context, runId, seed);
            WritePermit permit = gate.permit(project, previewedDigest,
                    previews.render(run, context, validator));
            begin(runId, run.nodes().size(), 0,
                    () -> executor.execute(permit, plan, run, context, this::record));
        } catch (RuntimeException e) {
            release(runId);
            throw e;
        }
        return runId;
    }

    /**
     * Resumes a halted or interrupted run in the background. The manifest is checked against
     * {@code project} before any ALM call (PROJECT_MISMATCH), the plan is re-resolved from its header
     * against freshly loaded metadata, and the permit is minted against the digest the header
     * recorded — so a resume executes the run that was approved, or nothing.
     *
     * @return the run id; a run that already finished is not queued again
     */
    public String resume(AlmProjectRef project, String runId) {
        gate.requireRunnable(project);
        requireRunId(runId);
        claim(runId);
        try {
            ManifestLine.Header header;
            int settled;
            try (Manifest manifest = manifests.openFor(project, runId)) {
                if (manifest.finished()) {
                    release(runId);
                    return runId;
                }
                header = manifest.header();
                settled = manifest.settledRows().size();
            }
            GenerationPlan plan = header.planFor(project);
            ProjectContext context = contexts.load(project);
            ResolvedRun run = resolver().resolve(plan, context, runId, header.seed());
            WritePermit permit = gate.permit(project, header.digest(),
                    previews.render(run, context, validator));
            begin(runId, run.nodes().size(), settled,
                    () -> executor.resume(permit, run, context, this::record));
        } catch (RuntimeException e) {
            release(runId);
            throw e;
        }
        return runId;
    }

    /**
     * Where a run stands: live progress when this BFF ran it, otherwise read back from its manifest
     * without opening it for writing.
     *
     * @throws NoSuchRunException when there is neither
     */
    public RunProgress status(String runId) {
        requireRunId(runId);
        RunProgress live = progress.get(runId);
        if (live != null) {
            return live;
        }
        Optional<Manifest> snapshot = manifests.snapshot(runId);
        String failure = failures.get(runId);
        if (snapshot.isEmpty()) {
            if (failure == null) {
                throw new NoSuchRunException(runId);
            }
            // The background task was refused before it created the manifest: nothing was written.
            return new RunProgress(runId, RunProgress.State.HALTED, 0, 0, null,
                    Optional.of(new ManifestLine.Halted(null, RowOutcome.Kind.NOT_SENT, "altalm.not-started",
                            failure, clock.instant())), Map.of(), Throughput.none());
        }
        try (Manifest manifest = snapshot.get()) {
            return fromManifest(manifest, failure);
        }
    }

    // ---- cleanup ------------------------------------------------------------------------------

    /**
     * Previews, and optionally executes, the removal of one run's records.
     *
     * <p>Executing re-takes the preview and deletes only if its digest equals
     * {@code previewedDigest} — the one the operator was shown — so a row that appeared in between is
     * never deleted unseen. It runs on the caller's thread, holding the job slot.
     *
     * @param previewedDigest required when {@code execute}; ignored otherwise
     */
    public Cleanup cleanup(AlmProjectRef project, String runId, CleanupMode mode, boolean execute,
                           String previewedDigest) {
        requireRunId(runId);
        if (mode == null) {
            throw new IllegalArgumentException("mode must be REPLAY or SWEEP");
        }
        if (!execute) {
            gate.requirePlannable(project);
            synchronized (slotLock) {
                if (runId.equals(active)) {
                    throw new GeneratorRefusedException(Refusal.Code.RUN_IN_PROGRESS,
                            "run " + runId + " is still running — clean it up once it has stopped");
                }
            }
            return new Cleanup(previewOf(project, runId, mode), null);
        }
        gate.requireRunnable(project);
        if (previewedDigest == null || previewedDigest.isBlank()) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_CHANGED,
                    "executing a cleanup needs the digest of the cleanup preview that was approved");
        }
        claim(runId);
        try {
            CleanupPreview current = previewOf(project, runId, mode);
            WritePermit permit = gate.permitCleanup(project, previewedDigest, runId, current.digest());
            CleanupResult result = cleaner.execute(permit, current);
            LOG.info("generator cleanup {} of run {} in {}: {} deleted, {} already absent, complete {}",
                    mode, runId, project.pseudonym(), result.deleted(), result.alreadyAbsent(),
                    result.complete());
            return new Cleanup(current, result);
        } finally {
            release(runId);
        }
    }

    // ---- shutdown -----------------------------------------------------------------------------

    /**
     * Stops after the row in flight settles: the executor appends a STOPPED Halted line and the run
     * stays resumable. Only a row that outlasts the grace period is interrupted — and an interrupted
     * row is still safe, because its Intent is on disk and resume looks it up before resending.
     */
    @PreDestroy
    public void shutdown() {
        executor.requestStop();
        worker.shutdown();
        try {
            if (!worker.awaitTermination(STOP_GRACE_SECONDS, TimeUnit.SECONDS)) {
                worker.shutdownNow();
            }
        } catch (InterruptedException e) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    // ==========================================================================================

    private PlanResolver resolver() {
        return new PlanResolver(gate.properties().getPrefix());
    }

    private CleanupPreview previewOf(AlmProjectRef project, String runId, CleanupMode mode) {
        return mode == CleanupMode.REPLAY
                ? cleaner.previewReplay(project, runId)
                : cleaner.previewSweep(project, runId);
    }

    private static AlmProjectRef projectOf(GenerationPlan plan) {
        if (plan == null) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID, "a plan is required");
        }
        return new AlmProjectRef(plan.domain(), plan.project());
    }

    private static void requireRunId(String runId) {
        if (runId == null || !RUN_ID.matcher(runId).matches()) {
            throw new IllegalArgumentException("a run id is six lower-case hex characters");
        }
    }

    private void claim(String runId) {
        synchronized (slotLock) {
            if (active != null) {
                throw new GeneratorRefusedException(Refusal.Code.RUN_IN_PROGRESS,
                        "a generator run or cleanup is already in progress on this BFF — one at a time");
            }
            active = runId;
        }
    }

    private void release(String runId) {
        synchronized (slotLock) {
            if (runId.equals(active)) {
                active = null;
            }
        }
    }

    /**
     * Records RUNNING before the task is queued — so a status call between here and the first row
     * never falls through to the manifest the task is about to write — and queues it.
     */
    private void begin(String runId, int total, int done, Supplier<RunProgress> body) {
        failures.remove(runId);
        progress.put(runId, new RunProgress(runId, RunProgress.State.RUNNING, done, total, null,
                Optional.empty(), Map.of(), Throughput.none()));
        try {
            worker.execute(() -> runTask(runId, body));
        } catch (RuntimeException e) {
            progress.remove(runId);
            throw e;
        }
    }

    /**
     * Runs one queued job. ⚠️ The slot is released <em>before</em> the final state is published: a
     * client that starts the next run the moment it sees FINISHED must not be told RUN_IN_PROGRESS.
     */
    private void runTask(String runId, Supplier<RunProgress> body) {
        RunProgress done = null;
        String failure = null;
        try {
            done = body.get();
            LOG.info("generator run {} ended {} ({}/{} rows)", runId, done.state(), done.done(), done.total());
        } catch (GeneratorRefusedException e) {
            // Pseudonymous by construction (Refusal's contract), so it may be logged and shown.
            failure = e.getMessage();
            LOG.warn("generator run {} refused in the background: {}", runId, e.getMessage());
        } catch (RuntimeException e) {
            // ⚠️ Never the message: an upstream exception's message may carry the request URL, and so
            // the real domain and project.
            failure = "the run stopped on an internal error (" + e.getClass().getSimpleName()
                    + "); it is resumable";
            LOG.error("generator run {} stopped on {}", runId, e.getClass().getName());
        } finally {
            release(runId);
            if (done != null) {
                progress.put(runId, done);
            } else {
                failures.put(runId, failure != null ? failure
                        : "the run stopped on an internal error; it is resumable");
                progress.remove(runId);
            }
        }
    }

    /**
     * The executor's per-row listener. Only RUNNING is published from here: the executor also reports
     * its terminal state through the listener, before it returns, and publishing that would show
     * FINISHED while the slot is still held — {@link #runTask} publishes it after releasing.
     */
    private void record(RunProgress p) {
        if (p.state() == RunProgress.State.RUNNING) {
            progress.put(p.runId(), p);
        }
    }

    private RunProgress fromManifest(Manifest manifest, String failure) {
        ManifestLine.Header header = manifest.header();
        Map<String, String> ids = new LinkedHashMap<>();
        manifest.settledRows().forEach((k, s) -> ids.put(k, s.id()));
        String lastKey = null;
        for (ManifestLine line : manifest.lines()) {
            if (line instanceof ManifestLine.Intent i) {
                lastKey = i.key();
            } else if (line instanceof ManifestLine.Settled s) {
                lastKey = s.key();
            }
        }
        RunProgress.State state;
        Optional<ManifestLine.Halted> halt = manifest.lastHalt();
        if (manifest.finished()) {
            state = RunProgress.State.FINISHED;
            halt = Optional.empty();
        } else if (halt.isPresent()) {
            state = RunProgress.State.HALTED;
            lastKey = halt.get().key();
        } else {
            state = RunProgress.State.INTERRUPTED;
            if (failure != null) {
                halt = Optional.of(new ManifestLine.Halted(lastKey, RowOutcome.Kind.MAY_HAVE_COMMITTED,
                        "altalm.internal-error", failure, clock.instant()));
            }
        }
        return new RunProgress(header.runId(), state, ids.size(), header.totalRows(), lastKey, halt, ids,
                Throughput.none());
    }

    /** For tests: the run holding the job slot, or null. */
    String activeRun() {
        synchronized (slotLock) {
            return active;
        }
    }
}
