package ai.surgeone.altalm.bff.alm.read;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Every project the API key can reach, as ALM itself lists them, so that a project created in ALM shows up without
 * anyone editing a list (user, 2026-12-21: "new project was created in alm but is not visible in alt alm. fix this and
 * dont hardcode such things").
 *
 * <p>One documented request, {@code GET /rest/domains?include-projects-info=y} (probe 74), answers every domain with
 * its projects. ⚠️ ALM's JSON is an XML conversion: a domain or project that is alone in its list arrives as an
 * <em>object</em>, not a one-element array. Probe 74's tenant has exactly one domain, so the array-only reading is the
 * one that would have passed every test written against a two-domain fixture and found nothing live.
 *
 * <p>Cached, because {@link AlmAccessPolicy} asks on every request. The list is refreshed when it is older than the
 * configured age, and earlier - at most once per {@link #MISS_REFRESH} - when someone asks for a project it does not
 * hold, which is exactly the case of a project created a minute ago. A failed read keeps the last list it had rather
 * than emptying it: an ALM blip must not make every discovered project vanish from the picker mid-session.
 */
public final class AlmProjectDirectory {

    /** How soon an unknown project may cause another read of the list: one per half-minute, not one per request. */
    public static final Duration MISS_REFRESH = Duration.ofSeconds(30);

    private static final Logger log = LoggerFactory.getLogger(AlmProjectDirectory.class);

    private final Supplier<String> source;
    private final Duration maxAge;
    private final Clock clock;

    private volatile Set<AlmProjectRef> projects = Set.of();
    private volatile Instant loadedAt;
    private volatile Instant attemptedAt;

    /**
     * @param source returns the body of {@code GET /rest/domains?include-projects-info=y}; throws when ALM cannot say
     * @param maxAge how old the list may grow before the next caller refreshes it
     */
    public AlmProjectDirectory(Supplier<String> source, Duration maxAge, Clock clock) {
        this.source = source;
        this.maxAge = maxAge;
        this.clock = clock;
    }

    /** The reachable projects, refreshed first if the list is older than its maximum age (or was never read). */
    public Set<AlmProjectRef> projects() {
        Instant at = loadedAt;
        if (at == null || at.plus(maxAge).isBefore(clock.instant())) {
            refresh(maxAge);
        }
        return projects;
    }

    /**
     * Whether ALM lists this project, re-reading the list once if it does not - throttled to {@link #MISS_REFRESH},
     * so a request for a project that really does not exist costs at most one extra ALM call per half-minute.
     */
    public boolean contains(AlmProjectRef project) {
        if (projects().contains(project)) {
            return true;
        }
        refresh(MISS_REFRESH);
        return projects.contains(project);
    }

    /**
     * Reads the list unless another attempt happened within {@code minGap}. Synchronized: N callers that all find it
     * stale cause one request, and the rest see its result.
     */
    private synchronized void refresh(Duration minGap) {
        Instant now = clock.instant();
        Instant tried = attemptedAt;
        if (tried != null && tried.plus(minGap).isAfter(now)) {
            return;
        }
        attemptedAt = now;
        try {
            projects = parse(source.get());
            loadedAt = now;
        } catch (RuntimeException unreadable) {
            // Keep what we had. The message is the exception's class only: ALM's error bodies can name projects.
            log.warn("could not list ALM projects ({}); keeping the last list ({} projects)",
                    unreadable.getClass().getSimpleName(), projects.size());
        }
    }

    /**
     * Parses {@code {"Domains":{"Domain":[{"Name":..,"Projects":{"Project":[{"Name":..}]}}]}}}, where any list of one
     * may be a bare object instead (probe 74). Sorted by domain then project, so the order does not depend on ALM's.
     *
     * @throws IllegalArgumentException when the body is not that document - never an empty set, which would read as
     *                                  "the key reaches nothing" and be cached as such
     */
    static Set<AlmProjectRef> parse(String json) {
        JsonNode domains;
        try {
            domains = new ObjectMapper().readTree(json == null ? "" : json).path("Domains");
        } catch (RuntimeException notJson) {
            throw new IllegalArgumentException("the project list is not JSON");
        }
        if (!domains.isObject()) {
            throw new IllegalArgumentException("the project list has no Domains");
        }
        var out = new java.util.ArrayList<AlmProjectRef>();
        for (JsonNode d : listOf(domains.path("Domain"))) {
            String domain = d.path("Name").asString("");
            if (domain.isBlank()) {
                continue;
            }
            for (JsonNode p : listOf(d.path("Projects").path("Project"))) {
                String project = p.path("Name").asString("");
                if (!project.isBlank()) {
                    out.add(new AlmProjectRef(domain, project));
                }
            }
        }
        out.sort(Comparator.comparing(AlmProjectRef::domain).thenComparing(AlmProjectRef::project));
        return Collections.unmodifiableSet(new LinkedHashSet<>(out));
    }

    /** An array as itself, a lone object as a list of one, anything else as nothing. */
    private static Iterable<JsonNode> listOf(JsonNode n) {
        if (n.isArray()) {
            return n;
        }
        return n.isObject() ? java.util.List.of(n) : java.util.List.of();
    }
}
