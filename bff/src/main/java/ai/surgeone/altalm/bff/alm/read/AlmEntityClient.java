package ai.surgeone.altalm.bff.alm.read;

import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.session.AlmDeadSession;
import ai.surgeone.altalm.bff.alm.session.AlmSession;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Reads entity collections from ALM. <strong>Reads only — this class has no write path at all.</strong>
 *
 * <p>That absence is deliberate rather than incidental. One API key reaches nine projects in this
 * tenant, of which exactly one is a sandbox; the other eight are other teams' live projects, granted
 * read-only (probe 16). A client that could write, guarded by a flag, would eventually write with the
 * flag set wrong. This one cannot, and every request additionally passes through
 * {@link AlmAccessPolicy#checkMethod} so the guarantee is enforced rather than merely intended.
 *
 * <p>Three probe-earned behaviours are wired in here:
 *
 * <ul>
 *   <li><strong>5xx reads are retried</strong> ({@link AlmReadRetry}, Q46) — a plain GET was seen to
 *       500 once and never again.
 *   <li><strong>{@code Accept} discipline</strong> — a missing or wrong {@code Accept} returns a
 *       branded HTML error page instead of parseable JSON ({@code api-ref} §3.4), so it is set on
 *       every call rather than left to a default.
 *   <li><strong>URIs are built with {@link URI#create}</strong>, never the String overload:
 *       {@code RestClient} treats braces as URI template variables, and ALM's query grammar is made
 *       of braces.
 * </ul>
 */
public final class AlmEntityClient {

    private final RestClient http;
    private final AlmCredentials credentials;
    private final AlmSessionPool pool;
    private final AlmAccessPolicy policy;
    private final AlmReadRetry retry;
    private final Duration borrowTimeout;

    public AlmEntityClient(RestClient http, AlmCredentials credentials, AlmSessionPool pool,
                           AlmAccessPolicy policy, AlmReadRetry retry, Duration borrowTimeout) {
        this.http = http;
        this.credentials = credentials;
        this.pool = pool;
        this.policy = policy;
        this.retry = retry;
        this.borrowTimeout = borrowTimeout;
    }

    /**
     * Fetches one page of a collection.
     *
     * @param project    which project to read — checked against the allowlist before any I/O
     * @param collection wire collection name, e.g. {@code requirements}
     * @param query      filter/paging/sort, or {@link AlmQuery#none()} for defaults
     */
    public AlmEntityPage page(AlmProjectRef project, String collection, AlmQuery query) {
        policy.checkMethod("GET", project);

        String url = project.restBase(credentials.baseUrl())
                + "/" + URLEncoder.encode(collection, StandardCharsets.UTF_8)
                + (query == null ? "" : query.toQueryString());

        return retry.call(() -> AlmEntityParser.parsePage(getBody(url)));
    }

    /**
     * Every row matching {@code query}, read page by page — for callers that must see the
     * <em>whole</em> answer (the generator's cleanup), where a first page read as "all of it" would
     * leave rows behind silently.
     *
     * <p>Pages of 500 via {@code start-index} (1-based). Stops when {@code TotalResults} rows are in
     * hand or a page comes back empty — never by asking past the end, which ALM answers with a
     * <strong>404, not an empty page</strong> (probe 15).
     *
     * @param query    filters and fields only; any paging it carries is replaced
     * @param maxRows  a hard ceiling: more matches than this is refused rather than half-read
     * @throws IllegalStateException when the collection reports more than {@code maxRows} matches,
     *                               or when paging stops making progress
     */
    public List<AlmEntityPage.AlmEntity> pageAll(AlmProjectRef project, String collection,
                                                 AlmQuery query, int maxRows) {
        final int pageSize = 500;
        AlmQuery base = query == null ? AlmQuery.none() : query;
        List<AlmEntityPage.AlmEntity> out = new java.util.ArrayList<>();
        int total = -1;
        while (total < 0 || out.size() < total) {
            AlmEntityPage page = page(project, collection,
                    base.pageSize(pageSize).startIndex(out.size() + 1));
            if (total < 0) {
                total = page.totalResults();
                if (total > maxRows) {
                    throw new IllegalStateException(collection + " reports " + total
                            + " matching rows, more than the " + maxRows + " this read allows");
                }
            }
            if (page.entities().isEmpty()) {
                break;
            }
            out.addAll(page.entities());
            if (out.size() > maxRows) {
                throw new IllegalStateException(collection + " returned more rows than it reported");
            }
        }
        return out;
    }

    /**
     * Rows of a tree whose parent is {@code parentId}. Used by {@link AlmTreeRoots} and by tree
     * expansion, which are the same query with different arguments.
     */
    public List<AlmTreeRoots.Row> childrenOf(AlmProjectRef project, String collection, int parentId) {
        AlmEntityPage page = page(project, collection,
                AlmQuery.none().filter("parent-id", String.valueOf(parentId))
                        .fields("id", "name")
                        .pageSize(2000));

        return page.entities().stream()
                .map(e -> new AlmTreeRoots.Row(
                        e.first("id").orElse(""),
                        e.first("name").orElse("")))
                .toList();
    }

    /**
     * Server-side group-by: {@code GET {collection}/groups/{field}}.
     *
     * <p>Uses plain {@code application/json}, not {@code schema=alm-web}. Probe 15 §15.2 established
     * that plain JSON already carries {@code size} and {@code expression} — everything a Group tab
     * needs, including the filter that drills into a group — so the dialect adds nothing here, and
     * adopting it on operations that do not advertise it is R15.
     */
    public List<AlmGroup> groups(AlmProjectRef project, String collection, String field) {
        return groups(project, collection, List.of(field));
    }

    /**
     * Nested group-by over up to three fields: {@code groups/a,b,c} (probe 47).
     *
     * <p>⚠️ The separator is a <strong>comma</strong>. A semicolon answers HTTP 200 grouped by the
     * first field only — a silently shallower answer, not an error. Each name is encoded on its own
     * and the commas are left literal, because the comma is structure here, not data.
     */
    public List<AlmGroup> groups(AlmProjectRef project, String collection, List<String> fields) {
        return groups(project, collection, fields, null);
    }

    /**
     * Nested group-by counting only the rows {@code filter} selects. Probe 62: {@code groups/{f}?query=...} honours
     * the query - {@code status["Not Covered"]} answered one group of 128, the collection's own TotalResults.
     * Only the filter clauses of {@code filter} matter; ALM's groups endpoint takes no paging.
     */
    public List<AlmGroup> groups(AlmProjectRef project, String collection, List<String> fields, AlmQuery filter) {
        policy.checkMethod("GET", project);

        String url = project.restBase(credentials.baseUrl())
                + "/" + URLEncoder.encode(collection, StandardCharsets.UTF_8)
                + "/groups/" + fields.stream()
                        .map(f -> URLEncoder.encode(f, StandardCharsets.UTF_8))
                        .collect(java.util.stream.Collectors.joining(","))
                + (filter == null ? "" : filter.toQueryString());

        return retry.call(() -> AlmGroupParser.parseGroups(getBody(url)));
    }

    /**
     * One record's change history: {@code GET {collection}/{id}/audits}.
     *
     * <p>A sub-resource of the record rather than a collection of its own, so it does not go through
     * {@link #page} — there is no query grammar here, no paging parameter, and the envelope is a
     * different shape entirely ({@link AlmAuditParser}).
     *
     * <p>⚠️ What comes back is <strong>partial by design of the server, not of this method</strong>:
     * probe 24 found creates and memo edits produce no entry at all. Callers must present it as
     * "recorded field changes", never as "everything that happened".
     */
    public List<AlmAudit> audits(AlmProjectRef project, String collection, String id) {
        policy.checkMethod("GET", project);

        String url = project.restBase(credentials.baseUrl())
                + "/" + URLEncoder.encode(collection, StandardCharsets.UTF_8)
                + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8)
                + "/audits";

        return retry.call(() -> AlmAuditParser.parseAudits(getBody(url)));
    }

    /**
     * The versions of one record in a version-controlled project (P6, #174): {@code {collection}/{id}/versions}
     * - each a full snapshot of the record with its {@code vc-*} fields (read on a VC project, 2026-12-02).
     * ⚠️ On a project WITHOUT version control ALM answers <strong>500</strong> "Version control opertion is not
     * allowed in non VC project" (sic) - callers ask only for a record that carries a {@code vc-status}.
     */
    public AlmEntityPage versions(AlmProjectRef project, String collection, String id) {
        policy.checkMethod("GET", project);

        String url = project.restBase(credentials.baseUrl())
                + "/" + URLEncoder.encode(collection, StandardCharsets.UTF_8)
                + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8)
                + "/versions";

        return retry.call(() -> AlmEntityParser.parsePage(getBody(url)));
    }

    /** The API user's name, read once: one BFF holds one API key, so it never changes while the process runs. */
    private volatile String apiUserName;

    /**
     * The name of the ALM user the API key acts as - {@code AuthenticationInfo.Username} from
     * {@code /v2/rest/is-authenticated} (2026-12-03: a real project user, which the {@code ALM_USER} cookie is not).
     * ALM attributes every write to this user anyway; a field that must name a creator (a resource's {@code owner},
     * probe 64) names it honestly.
     *
     * @throws IllegalStateException when ALM does not say
     */
    public String apiUserName() {
        String cached = apiUserName;
        if (cached != null) {
            return cached;
        }
        String body = retry.call(() -> getBody(credentials.baseUrl() + "/v2/rest/is-authenticated"));
        String name;
        try {
            name = new tools.jackson.databind.ObjectMapper().readTree(body).path("AuthenticationInfo")
                    .path("Username").asString("");
        } catch (RuntimeException unreadable) {
            name = "";
        }
        if (name.isBlank()) {
            throw new IllegalStateException("ALM did not name the API user");
        }
        apiUserName = name;
        return name;
    }

    /**
     * Every domain the API key can reach, with its projects: {@code GET /rest/domains?include-projects-info=y} (probe
     * 74), for {@link AlmProjectDirectory}. Site level, so no project is read and the access policy is not consulted -
     * listing which projects exist is what the policy's wildcard enrolment is built from.
     */
    public String siteProjectsJson() {
        return retry.call(() -> getBody(credentials.baseUrl() + "/rest/domains?include-projects-info=y"));
    }

    /**
     * The cells of one Dashboard View page (probe 65): {@code dashboard-pages/{id}/items} - each a
     * {@code dashboard-page-item} naming an {@code analysis-item-id} and its place in the page's grid. ⚠️ The entity
     * list calls the collection {@code dashboard-page-items}, which 404s at the top level and under the page; only
     * {@code items} answers.
     */
    public AlmEntityPage dashboardPageItems(AlmProjectRef project, String pageId) {
        policy.checkMethod("GET", project);

        String url = project.restBase(credentials.baseUrl())
                + "/dashboard-pages/" + URLEncoder.encode(pageId, StandardCharsets.UTF_8)
                + "/items?page-size=max";

        return retry.call(() -> AlmEntityParser.parsePage(getBody(url)));
    }

    /**
     * The project's favorites as ALM returns them (P6, #117/#160): {@code {"Favorites":[{id, name, is-public,
     * Filter:{Where:{Field:[{Name,Value}]}, Sort:{Field:[{Name,Direction,Order}]}, Entity, ..}, Layout:{columns:
     * [{Name,Width,Entity}]}}]}} - its own envelope, not {@code entities}, so returned raw for the caller to parse
     * (read 2026-12-02 on an enrolled project: every field name logical, every value a plain filter expression).
     */
    public String favoritesJson(AlmProjectRef project) {
        policy.checkMethod("GET", project);
        String url = project.restBase(credentials.baseUrl())
                + "/favorites?page-size=2000&fields=id,name,is-public,filter,layout";
        return retry.call(() -> getBody(url));
    }

    /** A {@link AlmTreeRoots} bound to one project. */
    public AlmTreeRoots treeRoots(AlmProjectRef project) {
        return new AlmTreeRoots((collection, parentId) -> childrenOf(project, collection, parentId));
    }

    /**
     * Issues the GET, translating a 5xx into the signal {@link AlmReadRetry} retries on.
     *
     * <p>{@code toEntity} rather than {@code body}: the status is needed to distinguish "retry this"
     * from "this request is wrong", and {@code retrieve().body()} would have already thrown.
     */
    private String getBody(String url) {
        AlmSession session;
        try {
            session = pool.borrow(borrowTimeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for an ALM session", e);
        }
        boolean dead = false;
        try {
            ResponseEntity<String> response = http.get()
                    .uri(almUri(url))
                    .header(HttpHeaders.COOKIE, session.cookieHeader())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    // Do not throw on non-2xx: a 5xx is a retry signal here, not an exception, and a
                    // 4xx carries a qccore error body worth surfacing verbatim.
                    .onStatus(status -> true, (req, res) -> { })
                    .toEntity(String.class);

            int status = response.getStatusCode().value();
            if (AlmDeadSession.answered(status, response.getBody())) {
                // Dropped, never released: released, it would go straight to the next caller, and the
                // grid failed on every other request (2026-12-01). AlmReadRetry asks again with a
                // fresh session.
                dead = true;
                pool.drop(session);
                throw new AlmReadRetry.StaleSession(status);
            }
            if (status >= 500) {
                throw new AlmReadRetry.Transient5xx(status);
            }
            if (status >= 400) {
                // api-ref §3.4: parse Id/Title, never branch on the status code — an out-of-range
                // page-size answers 404, which has nothing to do with the resource being absent.
                throw new IllegalArgumentException(
                        "ALM rejected the read (HTTP " + status + "): " + summarise(response.getBody()));
            }
            return response.getBody();
        } finally {
            if (!dead) {
                pool.release(session);
            }
        }
    }

    /**
     * Percent-encodes the characters ALM's query grammar is built from, so the result is a legal URI.
     *
     * <p>This is not cosmetic. ALM's grammar uses {@code { } [ ] ;} as structural characters, all of
     * which RFC 3986 forbids in a query unencoded. {@link URI#create} enforces that and throws —
     * which is how this was found, by a contract test failing with <em>"Illegal character in query at
     * index 121"</em> rather than by anything the server said. Every query-bearing read was broken;
     * the metadata client never hit it because its paths contain no braces.
     *
     * <p>The obvious escape — handing {@code RestClient} the URL as a String — is worse, because it
     * treats braces as URI template variables and ALM's grammar is made of braces.
     *
     * <p>So: encode them, which required knowing whether ALM accepts the encoded form. Probe 18 asked
     * directly, and raw versus percent-encoded produced identical results (HTTP 200, same
     * {@code TotalResults}) for {@code order-by}, multi-field {@code order-by}, and a {@code query}
     * filter containing brackets and a negative number.
     *
     * <p>Only structural grammar characters are touched — {@code ? & =} must survive as themselves,
     * and values were already encoded by {@link AlmQuery}.
     */
    static URI almUri(String url) {
        int q = url.indexOf('?');
        if (q < 0) {
            return URI.create(url);
        }
        String base = url.substring(0, q);
        String query = url.substring(q + 1)
                .replace("{", "%7B")
                .replace("}", "%7D")
                .replace("[", "%5B")
                .replace("]", "%5D")
                .replace(";", "%3B")
                .replace("|", "%7C")
                .replace(" ", "%20");
        return URI.create(base + "?" + query);
    }

    /** Trims an error body for a message without dumping a whole HTML page into a log. */
    private static String summarise(String body) {
        if (body == null || body.isBlank()) {
            return "<empty body>";
        }
        String flat = body.replaceAll("\\s+", " ").trim();
        return flat.length() <= 300 ? flat : flat.substring(0, 300) + "…";
    }
}
