package ai.surgeone.altalm.bff.generator.run;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Where a run stands.
 *
 * @param runId      the run
 * @param state      RUNNING while rows are being written; HALTED when a row did not settle (the run
 *                   is resumable); FINISHED when every row settled. INTERRUPTED is for a manifest
 *                   with no terminal line and no live task — reported by the HTTP layer (S5), never
 *                   by the executor itself
 * @param done       rows with a settled id, including rows a previous session settled
 * @param total      rows in the run
 * @param currentKey the row being written, or the last one touched
 * @param halt       why the run stopped, when it is HALTED
 * @param ids        node key → settled id, for every settled row. Only this BFF's operator sees it;
 *                   ids are not project names
 * @param throughput this session's measurements
 */
public record RunProgress(String runId, State state, int done, int total, String currentKey,
                          Optional<ManifestLine.Halted> halt, Map<String, String> ids,
                          Throughput throughput) {

    public enum State { RUNNING, HALTED, FINISHED, INTERRUPTED }

    public RunProgress {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(state, "state");
        halt = halt == null ? Optional.empty() : halt;
        ids = Collections.unmodifiableMap(new LinkedHashMap<>(ids == null ? Map.of() : ids));
        throughput = throughput == null ? Throughput.none() : throughput;
    }
}
