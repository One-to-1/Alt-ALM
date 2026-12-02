package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Starting a manual run of one test instance (P3, #72/#87).
 *
 * <p>{@code POST runs} cannot work on this server (probe 6, 8 attempts). What does: a status {@code PUT} on the
 * test instance, after which ALM synthesizes a {@code Fast_Run} with its run-steps copied from the test's design
 * steps, each {@code No Run}. Probe 49 (2026-12-02, reproduced twice) pinned what the UI must respect:
 * <ul>
 *   <li><strong>Every</strong> instance status PUT creates <strong>another</strong> run — {@code Not Completed},
 *       then {@code Passed}, then {@code Failed} left three runs. So the instance is written exactly once, to
 *       start; the verdict afterwards goes to the run ({@code PUT runs/{id}}), which creates nothing.</li>
 *   <li>{@code Not Completed} starts a run, so a run can exist before any verdict.</li>
 *   <li>The instance's status follows its <strong>latest</strong> run: setting the newest run's status moves the
 *       instance, setting an older one's does not.</li>
 *   <li>A run-step's status does not move the run's — the run's verdict is set by the user, not derived.</li>
 * </ul>
 * The run's name is server-generated ({@code Fast_Run_<date>}) and cannot be chosen.
 */
@Service
public class RunService {

    static final String STARTED = "Not Completed";

    private final RecordService records;
    private final AlmEntityClient reads;

    public RunService(RecordService records, AlmEntityClient reads) {
        this.records = records;
        this.reads = reads;
    }

    /**
     * Starts a run: one status PUT on the instance, then the run it made.
     *
     * @return the instance write's outcome, with {@code id} set to the NEW run's id — or null, and a detail
     *         saying so, when no new run can be found (the write's own outcome is kept: an UNKNOWN stays UNKNOWN)
     */
    public WriteDto.WriteResponse start(AlmProjectRef project, String instanceId) {
        if (instanceId == null || !instanceId.matches("\\d+")) {
            throw new IllegalArgumentException("a test instance id is required, got '" + instanceId + "'");
        }
        long before = latestRun(project, instanceId).map(Long::parseLong).orElse(0L);
        WriteDto.WriteResponse w = records.update(project, "test-instances", instanceId,
                Map.of("status", List.of(STARTED)), Map.of());
        if (!"COMMITTED".equals(w.outcome()) && !"UNKNOWN".equals(w.outcome())) {
            return w;
        }
        Optional<String> run = latestRun(project, instanceId).filter(id -> Long.parseLong(id) > before);
        if (run.isEmpty()) {
            return new WriteDto.WriteResponse(w.outcome(), null, w.verified(), w.retried(), w.errorId(),
                    "The test instance took the status, but no new run appeared. Reload the instance's runs "
                            + "before starting again: each start creates a run.", w.problems());
        }
        return new WriteDto.WriteResponse(w.outcome(), run.get(), w.verified(), w.retried(), w.errorId(),
                w.detail(), w.problems());
    }

    /** The newest run of an instance — runs bind to it through {@code testcycl-id} (probe 6). */
    /** Every run of one instance, oldest first - how the generator finds the run it started (P4b S2). */
    public List<String> runsOf(AlmProjectRef project, String instanceId) {
        if (instanceId == null || !instanceId.matches("\\d+")) {
            throw new IllegalArgumentException("a test instance id is required, got '" + instanceId + "'");
        }
        return reads.pageAll(project, "runs", AlmQuery.none().filter("testcycl-id", instanceId).fields("id")
                        .orderBy("id"), 1000).stream()
                .map(AlmEntityPage.AlmEntity::id).flatMap(Optional::stream).toList();
    }

    private Optional<String> latestRun(AlmProjectRef project, String instanceId) {
        AlmEntityPage page = reads.page(project, "runs", AlmQuery.none().filter("testcycl-id", instanceId)
                .fields("id").orderByDescending("id").pageSize(1));
        return page.entities().stream().findFirst().flatMap(AlmEntityPage.AlmEntity::id);
    }
}
