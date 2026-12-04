package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * My Homepage (P7b): the integration and migration landing page. READ-ONLY.
 *
 * <p>The census is the before/after fingerprint of a migration: how many of each thing a project holds, read live.
 * Probe 69 checked {@code TotalResults} at {@code page-size=1} against the rows actually returned at
 * {@code page-size=max} in all nine enrolled projects and all thirteen collections below - 117 of 117 matched - so one
 * one-row GET per collection is the count. (Probe 15's warning stands for {@code page-size=0}, which reports 0 on a
 * non-empty collection; this never sends it.)
 *
 * <p>"Changes since T" is a live query, never a local copy of ALM data (user, 2026-12-03): {@code last-modified >= T}
 * finds what was added or changed, in ALM's own clock, and a marker of ids finds what went.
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

    /** Collection to entity, for the metadata lookup that decides whether a row has a name to show. */
    private static final Map<String, String> ENTITY_OF = Map.ofEntries(Map.entry("requirements", "requirement"),
            Map.entry("tests", "test"), Map.entry("test-sets", "test-set"), Map.entry("test-instances", "test-instance"),
            Map.entry("runs", "run"), Map.entry("defects", "defect"), Map.entry("releases", "release"),
            Map.entry("release-cycles", "release-cycle"), Map.entry("test-folders", "test-folder"),
            Map.entry("test-set-folders", "test-set-folder"), Map.entry("requirement-coverages", "requirement-coverage"),
            Map.entry("defect-links", "defect-link"), Map.entry("req-traces", "req-trace"));

    /** ALM's own timestamp grammar. A since-value is ALM server time, compared by ALM - never converted here. */
    private static final Pattern ALM_DATETIME = Pattern.compile("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");

    /** The most rows one marker reads per collection; a bigger collection is refused rather than half-marked. */
    static final int MARKER_MAX_ROWS = 20_000;

    /** The most changed rows one changes read returns; the total says how many there were. */
    static final int CHANGES_MAX_ROWS = 500;

    /**
     * One project's counts. A collection that could not be read is in {@code errors} (message only) and absent from
     * {@code counts} - never a zero, which would read as "this project has none".
     *
     * @param readAt when the BFF read it, UTC: a census is a snapshot, and two compared without times prove nothing
     */
    public record Census(String project, String readAt, Map<String, Integer> counts, Map<String, String> errors) {
    }

    /**
     * A check's starting point, in ALM's own clock. Per collection: the newest {@code last-modified} ({@code mark}),
     * the ids that carry exactly that timestamp ({@code atMark} - a later {@code >= mark} query must not report them
     * as changed), and every id (deletions are not readable over REST: {@code deleted-asset-infos} 403,
     * {@code event-logs} 405 - so "what went" is "what was here and is not"). Ids and timestamps only.
     *
     * <p>{@code tracksModified} is false when the collection has rows and none carries a {@code last-modified} -
     * probe 69: every req-trace's is empty, so a since-query never sees a trace change. Additions and deletions are
     * still found, from the ids.
     */
    public record Mark(String collection, String mark, List<String> atMark, List<String> ids, boolean tracksModified,
                       String error) {
    }

    public record Marker(String project, String readAt, List<Mark> collections) {
    }

    /** One row: its id, its name where the entity has one, and ALM's timestamp verbatim (ALM server time). */
    public record Change(String id, String name, String lastModified) {
    }

    /** Rows of one collection, newest first. {@code total} is ALM's count of all matches; rows stop at a cap. */
    public record Changes(String collection, int total, List<Change> rows, String error) {
    }

    private final AlmEntityClient entities;
    private final AlmMetadataCatalog metadata;

    public HomeService(AlmEntityClient entities, AlmMetadataCatalog metadata) {
        this.entities = entities;
        this.metadata = metadata;
    }

    /** Reads every census collection of one project, concurrently (one session each, from the pool). */
    public Census census(AlmProjectRef project) {
        String readAt = now();
        Map<String, Future<Integer>> pending = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> errors = new LinkedHashMap<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String collection : CENSUS) {
                pending.put(collection, pool.submit(() -> entities
                        .page(project, collection, AlmQuery.none().fields("id").pageSize(1)).totalResults()));
            }
            for (Map.Entry<String, Future<Integer>> e : pending.entrySet()) {
                Integer n = await(e.getValue(), msg -> {
                    errors.put(e.getKey(), msg);
                    return null;
                });
                if (n != null) {
                    counts.put(e.getKey(), n);
                }
            }
        }
        return new Census(label(project), readAt, counts, errors);
    }

    /** Reads a marker for every census collection. */
    public Marker marker(AlmProjectRef project) {
        String readAt = now();
        List<Mark> out = new ArrayList<>();
        Map<String, Future<Mark>> pending = new LinkedHashMap<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String collection : CENSUS) {
                pending.put(collection, pool.submit(() -> markOf(project, collection)));
            }
            for (Map.Entry<String, Future<Mark>> e : pending.entrySet()) {
                out.add(await(e.getValue(), msg -> new Mark(e.getKey(), null, List.of(), List.of(), true, msg)));
            }
        }
        return new Marker(label(project), readAt, out);
    }

    private Mark markOf(AlmProjectRef project, String collection) {
        List<AlmEntityPage.AlmEntity> rows = entities.pageAll(project, collection,
                AlmQuery.none().fields("id", "last-modified"), MARKER_MAX_ROWS);
        String mark = null;
        List<String> ids = new ArrayList<>(rows.size());
        for (AlmEntityPage.AlmEntity row : rows) {
            row.id().ifPresent(ids::add);
            String lm = row.first("last-modified").orElse("");
            if (!lm.isBlank() && (mark == null || lm.compareTo(mark) > 0)) {
                mark = lm;
            }
        }
        List<String> atMark = new ArrayList<>();
        if (mark != null) {
            for (AlmEntityPage.AlmEntity row : rows) {
                if (mark.equals(row.first("last-modified").orElse(null))) {
                    row.id().ifPresent(atMark::add);
                }
            }
        }
        return new Mark(collection, mark, atMark, ids, rows.isEmpty() || mark != null, null);
    }

    /**
     * The rows of one collection modified at or after {@code since} (ALM server time, {@code yyyy-MM-dd HH:mm:ss}),
     * newest first, at most {@link #CHANGES_MAX_ROWS}. ALM does the comparison in its own clock, so no time zone is
     * assumed anywhere.
     */
    public Changes changes(AlmProjectRef project, String collection, String since) {
        requireCensus(collection);
        if (since == null || !ALM_DATETIME.matcher(since).matches()) {
            throw new IllegalArgumentException("since must be ALM's 'yyyy-MM-dd HH:mm:ss'");
        }
        return newest(project, collection, AlmQuery.none().filterRaw("last-modified", atOrAfter(since)),
                CHANGES_MAX_ROWS);
    }

    /** The {@code limit} most recently modified rows of every census collection (at most 100 each). */
    public List<Changes> recent(AlmProjectRef project, int limit) {
        int n = Math.max(1, Math.min(limit, 100));
        List<Changes> out = new ArrayList<>();
        Map<String, Future<Changes>> pending = new LinkedHashMap<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String collection : CENSUS) {
                // Only rows that HAVE a timestamp: in a DESC order ALM puts empty last-modified first (live, test
                // folders: 2 of the top 5 were empty), which would let undated rows crowd out the newest real ones.
                pending.put(collection, pool.submit(() -> newest(project, collection, AlmQuery.none()
                        .filterRaw("last-modified", atOrAfter("1970-01-01 00:00:00")), n)));
            }
            for (Map.Entry<String, Future<Changes>> e : pending.entrySet()) {
                out.add(await(e.getValue(), msg -> new Changes(e.getKey(), 0, List.of(), msg)));
            }
        }
        return out;
    }

    private Changes newest(AlmProjectRef project, String collection, AlmQuery base, int cap) {
        boolean named = hasField(project, collection, "name");
        AlmQuery q = (named ? base.fields("id", "name", "last-modified") : base.fields("id", "last-modified"))
                .orderByDescending("last-modified").pageSize(cap);
        AlmEntityPage page = entities.page(project, collection, q);
        List<Change> rows = new ArrayList<>(page.entities().size());
        for (AlmEntityPage.AlmEntity row : page.entities()) {
            String lm = row.first("last-modified").orElse("");
            if (lm.isBlank()) {
                continue; // probe 69: a req-trace never has one, so it is not "a change" at any time
            }
            rows.add(new Change(row.id().orElse(null), named ? row.first("name").orElse(null) : null, lm));
        }
        return new Changes(collection, page.totalResults(), rows, null);
    }

    private boolean hasField(AlmProjectRef project, String collection, String field) {
        try {
            return metadata.fields(project, ENTITY_OF.get(collection)).stream()
                    .map(FieldDescriptor::name).anyMatch(field::equals);
        } catch (RuntimeException e) {
            if (e instanceof AlmAccessPolicy.AccessDeniedException denied) {
                throw denied;
            }
            return false; // no metadata: ask for less rather than for a field that may not exist
        }
    }

    /** {@code >="T"}, URL-encoded for {@link AlmQuery#filterRaw}. Quoted: the value holds a space (probe 26). */
    private static String atOrAfter(String almTimestamp) {
        return URLEncoder.encode(">=\"" + almTimestamp + "\"", StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void requireCensus(String collection) {
        if (!CENSUS.contains(collection)) {
            throw new IllegalArgumentException("not a homepage collection: " + collection);
        }
    }

    private static String label(AlmProjectRef project) {
        return project.domain() + "/" + project.project();
    }

    private static String now() {
        return OffsetDateTime.now(ZoneOffset.UTC).withNano(0).toString();
    }

    /** A future's value; a policy refusal propagates (the whole answer is 403), anything else becomes {@code onError}. */
    private static <T> T await(Future<T> f, Function<String, T> onError) {
        try {
            return f.get();
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            if (cause instanceof AlmAccessPolicy.AccessDeniedException denied) {
                throw denied;
            }
            return onError.apply(cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return onError.apply("interrupted");
        }
    }
}
