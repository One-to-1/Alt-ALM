package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.alm.read.AlmUpstreamErrors;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import ai.surgeone.altalm.bff.generator.GeneratorService;
import ai.surgeone.altalm.bff.generator.run.ManifestLine;
import ai.surgeone.altalm.bff.generator.run.ManifestStore;
import ai.surgeone.altalm.bff.generator.run.RunProgress;
import ai.surgeone.altalm.bff.ota.OtaSidecarClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * My Homepage's connection-health card (P7b slice 5): is ALM answering for this project with this key, how busy is the
 * session pool, what has ALM answered badly lately, is the Windows add-on (OTA sidecar) up, and what has the record
 * generator run recently. Read-only; one small ALM read per request.
 *
 * <p>Nothing here can carry a secret or another team's data: the ALM check reports a status and a time, never a
 * message (an exception's text can hold the host); runs are named by their run id and project pseudonym.
 */
@Service
public class HealthService {

    /** The window the error counts cover. */
    static final Duration WINDOW = Duration.ofHours(1);
    /** The newest runs listed. */
    static final int RUNS = 5;
    /** Any small, always-present collection proves the key, a session and the project in one read. */
    static final String PROBE_COLLECTION = "releases";

    private static final ObjectMapper JSON = new ObjectMapper();

    public record Alm(boolean ok, long millis, String problem) {
    }

    public record Pool(int live, int idle, int max) {
    }

    public record Upstream(int windowMinutes, int read5xx, int readFailed, int sessionsDropped, int writeUnknown,
            String last, String lastKind, int lastStatus) {
    }

    /** {@code reachable} is null when no sidecar is configured. */
    public record Sidecar(boolean configured, Boolean reachable, Boolean otaRegistered, Integer bits) {
    }

    public record Run(String runId, boolean thisProject, String project, String startedAt, int total, String state,
            int done) {
    }

    public record Health(String checkedAt, Alm alm, Pool pool, Upstream upstream, Sidecar sidecar, List<Run> runs,
            String runsProblem) {
    }

    private final AlmEntityClient entities;
    private final AlmSessionPool pool;
    private final AlmUpstreamErrors errors;
    private final OtaSidecarClient sidecar;
    private final ManifestStore manifests;
    private final GeneratorService generator;
    private final Clock clock;

    @Autowired
    public HealthService(AlmEntityClient entities, AlmSessionPool pool, AlmUpstreamErrors errors,
            OtaSidecarClient sidecar, ManifestStore manifests, GeneratorService generator) {
        this(entities, pool, errors, sidecar, manifests, generator, Clock.systemUTC());
    }

    HealthService(AlmEntityClient entities, AlmSessionPool pool, AlmUpstreamErrors errors, OtaSidecarClient sidecar,
            ManifestStore manifests, GeneratorService generator, Clock clock) {
        this.entities = entities;
        this.pool = pool;
        this.errors = errors;
        this.sidecar = sidecar;
        this.manifests = manifests;
        this.generator = generator;
        this.clock = clock;
    }

    public Health check(AlmProjectRef project) {
        // The ALM read first, so the pool and error figures below include it.
        Alm alm = probeAlm(project);
        Pool p = new Pool(pool.liveCount(), pool.idleCount(), pool.maxSize());
        AlmUpstreamErrors.Summary s = errors.summary(WINDOW);
        AlmUpstreamErrors.Event last = s.last();
        Upstream upstream = new Upstream((int) WINDOW.toMinutes(), s.counts().get(AlmUpstreamErrors.Kind.READ_5XX),
                s.counts().get(AlmUpstreamErrors.Kind.READ_FAILED),
                s.counts().get(AlmUpstreamErrors.Kind.SESSION_DROPPED),
                s.counts().get(AlmUpstreamErrors.Kind.WRITE_UNKNOWN),
                last == null ? null : last.at().toString(), last == null ? null : last.kind().name(),
                last == null ? 0 : last.status());
        List<Run> runs = List.of();
        String runsProblem = null;
        try {
            runs = recentRuns(project);
        } catch (RuntimeException e) {
            runsProblem = "The generator's run records could not be read.";
        }
        return new Health(clock.instant().toString(), alm, p, upstream, probeSidecar(), runs, runsProblem);
    }

    private Alm probeAlm(AlmProjectRef project) {
        long start = System.nanoTime();
        try {
            entities.page(project, PROBE_COLLECTION, AlmQuery.none().fields("id").pageSize(1));
            return new Alm(true, elapsed(start), null);
        } catch (AlmAccessPolicy.AccessDeniedException e) {
            throw e; // not enrolled: the controller's 403, like every other card
        } catch (AlmReadRetry.ReadFailedException e) {
            return new Alm(false, elapsed(start), "ALM answered HTTP " + e.status() + " to every attempt.");
        } catch (RuntimeException e) {
            // The class name only: an exception's message can carry the host.
            return new Alm(false, elapsed(start), "The request did not complete (" + e.getClass().getSimpleName()
                    + ").");
        }
    }

    private static long elapsed(long start) {
        return Duration.ofNanos(System.nanoTime() - start).toMillis();
    }

    private Sidecar probeSidecar() {
        if (!sidecar.configured()) {
            return new Sidecar(false, null, null, null);
        }
        OtaSidecarClient.Outcome out = sidecar.health();
        if (!out.ok()) {
            return new Sidecar(true, false, null, null);
        }
        try {
            JsonNode body = JSON.readTree(out.body());
            JsonNode registered = body.get("otaRegistered");
            JsonNode bits = body.get("bits");
            return new Sidecar(true, true, registered == null ? null : registered.asBoolean(),
                    bits == null ? null : bits.asInt());
        } catch (RuntimeException e) {
            return new Sidecar(true, true, null, null);
        }
    }

    /** The newest runs, newest first, each with its state as the generator reports it. */
    private List<Run> recentRuns(AlmProjectRef project) {
        List<ManifestLine.Header> headers = new ArrayList<>(manifests.list());
        headers.sort((a, b) -> compareStarted(b.startedAt(), a.startedAt()));
        String mine = project.pseudonym();
        List<Run> out = new ArrayList<>();
        for (ManifestLine.Header h : headers.subList(0, Math.min(RUNS, headers.size()))) {
            String state = null;
            int done = 0;
            try {
                RunProgress progress = generator.status(h.runId());
                state = progress.state().name();
                done = progress.done();
            } catch (RuntimeException e) {
                // A run whose file cannot be read back still shows; its state is just unknown.
            }
            out.add(new Run(h.runId(), mine.equals(h.projectPseudonym()), h.projectPseudonym(),
                    h.startedAt() == null ? null : h.startedAt().toString(), h.totalRows(), state, done));
        }
        return out;
    }

    private static int compareStarted(Instant a, Instant b) {
        if (a == null) {
            return b == null ? 0 : -1;
        }
        return b == null ? 1 : a.compareTo(b);
    }

}
