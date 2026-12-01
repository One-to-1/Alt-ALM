package ai.surgeone.altalm.bff.alm.metadata;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.session.AlmDeadSession;
import ai.surgeone.altalm.bff.alm.session.AlmSession;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Fetches field metadata over HTTP and hands it to {@link AlmMetadataParser}.
 *
 * <p>This class exists so the parser can stay HTTP-free and testable offline against the redacted
 * fixtures. The split is deliberate: parsing is where the surprising, probe-earned knowledge lives
 * (the {@code {"Fields":{"Field":[…]}}} nesting, lowerCamel property names, the closed 8-type
 * system), and none of that should require a server to test.
 */
public final class AlmMetadataClient {

    private final RestClient http;
    private final AlmCredentials credentials;
    private final AlmSessionPool pool;
    private final Duration borrowTimeout;

    public AlmMetadataClient(RestClient http, AlmCredentials credentials, AlmSessionPool pool,
                             Duration borrowTimeout) {
        this.http = http;
        this.credentials = credentials;
        this.pool = pool;
        this.borrowTimeout = borrowTimeout;
    }

    /**
     * Fetches field metadata for the credentialed (sandbox) project.
     *
     * @param entity wire entity name, e.g. {@code requirement} or {@code test-parameter}
     * @return descriptors in server order
     */
    public List<FieldDescriptor> fetchFields(String entity) {
        return fetchFields(new AlmProjectRef(credentials.domain(), credentials.project()), entity);
    }

    /**
     * Fetches field metadata for a specific project.
     *
     * <p>The project parameter is not a generalisation for its own sake. ALM customization is
     * per project — field sets, labels and list bindings all differ — so rendering one project's
     * grid from another's metadata produces a plausible-looking, wrong grid. That became a live
     * risk the moment P1 started reading a project nobody here configured (probe 16), which is
     * exactly the failure ADR 0005 exists to prevent.
     *
     * @param project which project's customization to read; access-checked by the caller's policy
     * @param entity  wire entity name
     */
    public List<FieldDescriptor> fetchFields(AlmProjectRef project, String entity) {
        return AlmMetadataParser.parseFields(getCustomization(project, entity, "fields"));
    }

    /**
     * Fetches the relation list for one entity — the candidate set for the detail pane's
     * related-entity tabs (probe 21.6, captured as fixtures by probe 22).
     *
     * <p>⚠️ The <strong>trailing slash matters</strong>: the path is {@code …/relations/}, not
     * {@code …/relations}, unlike its {@code fields} sibling.
     */
    /**
     * The field set for one subtype: {@code customization/entities/{e}/types/{id}/fields}.
     *
     * <p>Same envelope and same parser as the entity-level read — probe 25 confirmed the payloads
     * are identical in shape, differing only in which fields are present.
     *
     * <p>⚠️ Not every entity answers this. On the probed project only {@code requirement} has
     * subtypes at all: {@code test}, {@code test-set} and {@code run} return an empty type list, and
     * {@code defect} returns <strong>HTTP 500</strong>. Callers must therefore treat a failure here
     * as "fall back to the entity-level set", never as an error worth surfacing.
     */
    public List<FieldDescriptor> fetchTypeFields(AlmProjectRef project, String entity, String typeId) {
        return AlmMetadataParser.parseFields(
                getCustomization(project, entity, "types/" + typeId + "/fields"));
    }

    /**
     * An entity's subtypes.
     *
     * <p>⚠️ Callers must gate this: {@code defect}'s types endpoint returns HTTP 500 and a failed
     * metadata load is deliberately not cached, so an unconditional call fires a failing request
     * every time a defect is opened.
     */
    public List<AlmEntityType> fetchTypes(AlmProjectRef project, String entity) {
        return AlmEntityTypeParser.parse(getCustomization(project, entity, "types"));
    }

    public List<AlmRelation> fetchRelations(AlmProjectRef project, String entity) {
        return AlmRelationParser.parseRelations(getCustomization(project, entity, "relations/"));
    }

    /**
     * Every lookup list in a project, with its items — <strong>one request for all of them</strong>.
     *
     * <p>The collection inlines items (39 lists / 125 items on the sandbox), so there is no per-list
     * fetch to do and no N+1 to avoid. Not under {@code customization/entities/...} like the field
     * and relation reads, hence its own path rather than a {@code getCustomization} call.
     */
    public java.util.Map<Integer, AlmList> fetchLists(AlmProjectRef project) {
        return AlmListParser.parse(getPath(
                project.restBase(credentials.baseUrl()) + "/customization/used-lists"));
    }

    /**
     * The project's users, {@code customization/users} — one request, JSON (probe 42(d)). Users are
     * personal data: the result is never logged (see {@link AlmUser#toString}).
     */
    public List<AlmUser> fetchUsers(AlmProjectRef project) {
        return AlmUserParser.parse(getPath(project.restBase(credentials.baseUrl()) + "/customization/users"));
    }

    private String getCustomization(AlmProjectRef project, String entity, String sub) {
        return getPath(project.restBase(credentials.baseUrl()) + "/customization/entities/"
                + URLEncoder.encode(entity, StandardCharsets.UTF_8) + "/" + sub);
    }

    /** One authenticated GET, borrowing and releasing a pooled session. */
    private String getPath(String path) {
        // A dead session (AlmDeadSession) is dropped and the read asked once more on a fresh one:
        // released, it would go to the next caller and fail them too (2026-12-01).
        for (int attempt = 1; ; attempt++) {
            AlmSession session;
            try {
                session = pool.borrow(borrowTimeout);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for an ALM session", e);
            }
            boolean dead = false;
            try {
                return http.get()
                        // URI, not the String overload: that one treats braces as URI variables, and ALM
                        // query syntax is made of braces. Harmless here, a trap the moment this is copied.
                        .uri(URI.create(path))
                        .header(HttpHeaders.COOKIE, session.cookieHeader())
                        .accept(MediaType.APPLICATION_JSON)
                        .retrieve()
                        .body(String.class);
            } catch (RestClientResponseException e) {
                if (!AlmDeadSession.answered(e.getStatusCode().value(), e.getResponseBodyAsString())) {
                    throw e;
                }
                dead = true;
                pool.drop(session);
                if (attempt >= 2) {
                    throw e;
                }
            } finally {
                if (!dead) {
                    pool.release(session);
                }
            }
        }
    }
}
