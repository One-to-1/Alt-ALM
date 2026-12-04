package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.stereotype.Service;

/**
 * My Homepage (P7b): the integration and migration landing page. READ-ONLY.
 *
 * <p>The census is the before/after fingerprint of a migration: how many of each thing a project holds, read live.
 * Probe 69 checked {@code TotalResults} at {@code page-size=1} against the rows actually returned at
 * {@code page-size=max} in all nine enrolled projects and all thirteen collections below - 117 of 117 matched - so one
 * one-row GET per collection is the count. (Probe 15's warning stands for {@code page-size=0}, which reports 0 on a
 * non-empty collection; this never sends it.)
 */
@Service
public class HomeService {

    /**
     * What the census counts, in display order: the work items, then the release tree, then the folder trees, then the
     * links between records. Every one is a first-level REST collection with a {@code last-modified} field (probe 69).
     */
    public static final List<String> CENSUS = List.of("requirements", "tests", "test-sets", "test-instances", "runs",
            "defects", "releases", "release-cycles", "test-folders", "test-set-folders", "requirement-coverages",
            "defect-links", "req-traces");

    /**
     * One project's counts. A collection that could not be read is in {@code errors} (message only) and absent from
     * {@code counts} - never a zero, which would read as "this project has none".
     *
     * @param readAt when the BFF read it, UTC: a census is a snapshot, and two compared without times prove nothing
     */
    public record Census(String project, String readAt, Map<String, Integer> counts, Map<String, String> errors) {
    }

    private final AlmEntityClient entities;

    public HomeService(AlmEntityClient entities) {
        this.entities = entities;
    }

    /** Reads every census collection of one project, concurrently (one session each, from the pool). */
    public Census census(AlmProjectRef project) {
        String readAt = OffsetDateTime.now(ZoneOffset.UTC).withNano(0).toString();
        Map<String, Future<Integer>> pending = new LinkedHashMap<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String collection : CENSUS) {
                pending.put(collection, pool.submit(() -> entities
                        .page(project, collection, AlmQuery.none().fields("id").pageSize(1)).totalResults()));
            }
            Map<String, Integer> counts = new LinkedHashMap<>();
            Map<String, String> errors = new LinkedHashMap<>();
            for (Map.Entry<String, Future<Integer>> e : pending.entrySet()) {
                try {
                    counts.put(e.getKey(), e.getValue().get());
                } catch (java.util.concurrent.ExecutionException ex) {
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    // The policy refusing the project is the caller's answer (403), not a per-collection gap.
                    if (cause instanceof ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy.AccessDeniedException denied) {
                        throw denied;
                    }
                    errors.put(e.getKey(), cause.getMessage() == null ? cause.getClass().getSimpleName()
                            : cause.getMessage());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    errors.put(e.getKey(), "interrupted");
                }
            }
            return new Census(project.domain() + "/" + project.project(), readAt, counts, errors);
        }
    }
}
