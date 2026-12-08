package ai.surgeone.altalm.bff.alm.write;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmUpstreamErrors;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.session.AlmDeadSession;
import ai.surgeone.altalm.bff.alm.session.AlmSession;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * The one place Alt-ALM writes to ALM. Every hazard probing found lives here rather than at a call
 * site, because each of them is invisible at the call site and fatal exactly once.
 *
 * <p>What this class exists to make unavoidable:
 *
 * <ul>
 *   <li><strong>The access rule.</strong> {@link AlmAccessPolicy#checkMethod} runs before any I/O.
 *       There is no flag, no override, no test bypass. ⚠️ Since the user lifted the sandbox-only
 *       rule on 2026-08-18 it permits writes to every <em>enrolled</em> project — enrolment is the
 *       only control, and eight of the nine enrolled projects belong to other teams (probe 16).
 *   <li><strong>Field order is load-bearing.</strong> Bodies are built by {@link AlmEntityBody},
 *       which orders deterministically; a wrong order produces opaque NPE-style 500s that differ
 *       between runs because hash iteration order does (probe 4).
 *   <li><strong>A 5xx may have committed the row.</strong> Classified {@link AlmWriteOutcome#UNKNOWN}
 *       and returned as such. This class will not retry it and will not call it a failure — see
 *       {@link #verify}.
 *   <li><strong>Metadata lies about what a create requires.</strong> One narrow retry, once, on the
 *       server naming a missing physical column (probe 9).
 *   <li><strong>XSRF.</strong> {@code X-XSRF-TOKEN} on every non-GET; without it ALM answers 401,
 *       which reads like an auth expiry and is not one.
 * </ul>
 *
 * <p>⚠️ <strong>Single-entity only, and that is the server's limit, not a simplification.</strong>
 * Probe 29 established there is no bulk write here: a multi-entity JSON body is parsed as one entity
 * and 500s on the missing top-level {@code Fields}, and the XML {@code <Entities>} wrapper is
 * refused 400 while the same builder's single {@code <Entity>} commits 201. Anything resembling a
 * batch is a client-side loop over these methods, with per-row outcomes and <em>no transaction</em>
 * — do not add a method here that implies otherwise.
 *
 * <p>⚠️ <strong>A memo PUT replaces the field.</strong> There is no server-side append (probe 30), so
 * an "add a comment" caller that hands {@link #update} only the new text destroys the record's whole
 * comment history and gets HTTP 200 for it. Read-modify-write belongs above this class; this note is
 * here because this is where someone will be standing when they need it.
 */
public final class AlmWriteClient {

    private static final Logger LOG = LoggerFactory.getLogger(AlmWriteClient.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final RestClient http;
    private final AlmCredentials credentials;
    private final AlmSessionPool pool;
    private final AlmAccessPolicy policy;
    private final AlmFieldResolver fieldResolver;
    private final Duration borrowTimeout;
    private final AlmUpstreamErrors errors;

    public AlmWriteClient(RestClient http, AlmCredentials credentials, AlmSessionPool pool,
                          AlmAccessPolicy policy, AlmFieldResolver fieldResolver,
                          Duration borrowTimeout) {
        this(http, credentials, pool, policy, fieldResolver, borrowTimeout, new AlmUpstreamErrors());
    }

    /** As above, telling {@code errors} about every write whose outcome is unknown (the health card). */
    public AlmWriteClient(RestClient http, AlmCredentials credentials, AlmSessionPool pool,
                          AlmAccessPolicy policy, AlmFieldResolver fieldResolver,
                          Duration borrowTimeout, AlmUpstreamErrors errors) {
        this.errors = errors;
        this.http = http;
        this.credentials = credentials;
        this.pool = pool;
        this.policy = policy;
        this.fieldResolver = fieldResolver == null ? AlmFieldResolver.none() : fieldResolver;
        this.borrowTimeout = borrowTimeout;
    }

    /**
     * Creates one row: {@code POST {collection}}.
     *
     * @param body the entity, already carrying its own {@code Type} and ordered deterministically
     * @return the outcome. ⚠️ Check {@link AlmWriteResult#needsVerification()} — a returned
     *         {@code UNKNOWN} is not a failure and must not be retried blind
     */
    public AlmWriteResult create(AlmProjectRef project, String collection, AlmEntityBody body) {
        policy.checkMethod("POST", project);
        return send(project, "POST", collectionUrl(project, collection), body, collection);
    }

    /**
     * Updates one row: {@code PUT {collection}/{id}}.
     *
     * <p>⚠️ Partial by field, total by value: fields absent from {@code body} are left alone, but a
     * field that <em>is</em> present is replaced outright — including memo fields, which is how a
     * naive comment write erases comment history (probe 30).
     */
    public AlmWriteResult update(AlmProjectRef project, String collection, String id,
                                 AlmEntityBody body) {
        policy.checkMethod("PUT", project);
        requireId(id);
        return send(project, "PUT", recordUrl(project, collection, id), body, collection);
    }

    /** The three version-control operations (P6, #177), each a POST under {@code {collection}/{id}/versions/}. */
    public enum VcOperation {
        CHECK_OUT("check-out"), CHECK_IN("check-in"), UNDO_CHECK_OUT("undo-check-out");

        private final String path;

        VcOperation(String path) {
            this.path = path;
        }

        public String path() {
            return path;
        }
    }

    /**
     * One version-control operation (P6, #177): {@code POST {collection}/{id}/versions/{op}}, per OpenText's REST
     * reference (check-out / check-in / undo-check-out pages). {@code jsonBody} is the operation's parameters -
     * {@code {"CheckOutParameters":{...}}} or {@code {"CheckInParameters":{...}}} - or null to send none: "If no XML
     * is sent, do not specify a content-type header", which is what a null payload does here.
     *
     * <p>A 5xx is UNKNOWN like every write; the caller resolves it by re-reading {@code vc-status}.
     */
    public AlmWriteResult versionControl(AlmProjectRef project, String collection, String id, VcOperation op,
                                         String jsonBody) {
        policy.checkMethod("POST", project);
        requireId(id);
        String url = recordUrl(project, collection, id) + "/versions/" + op.path();
        return attempt("POST", url, jsonBody == null ? null : MediaType.APPLICATION_JSON, jsonBody).toResult(false);
    }

    /**
     * Saves an ALM favorite (P6, #117/#160): {@code POST favorites} with the JSON mirror of the favorite's read shape
     * ({@code module-id, parent-id, name, is-public, Filter, Layout}) - not an entity {@code Fields} body (probe 57).
     * The answer is that same shape with a top-level {@code id}. A 5xx is UNKNOWN like every write.
     */
    public AlmWriteResult createFavorite(AlmProjectRef project, String jsonBody) {
        policy.checkMethod("POST", project);
        return attempt("POST", collectionUrl(project, "favorites"), MediaType.APPLICATION_JSON, jsonBody)
                .toResult(false);
    }

    /**
     * Deletes one row: {@code DELETE {collection}/{id}}.
     *
     * <p>⚠️ ALM does not cascade the way a caller tends to assume. An OTA folder delete leaves the
     * tests inside it orphaned (probe 8), and a test set deleted before its instances orphans those.
     * Deleting a container is not deleting its contents; work bottom-up.
     */
    public AlmWriteResult delete(AlmProjectRef project, String collection, String id) {
        policy.checkMethod("DELETE", project);
        requireId(id);
        return send(project, "DELETE", recordUrl(project, collection, id), null, collection);
    }

    /**
     * What an upload did: the write outcome, and the name ALM actually stored the file under.
     *
     * <p>⚠️ {@code storedName} is not decoration. Probe 40: a second upload of {@code a.txt} to the
     * same record answers <strong>201</strong> and stores the file as {@code a1.txt} — the name the
     * caller sent is not necessarily the name that exists. It is empty unless ALM said so in a
     * committed response.
     */
    public record UploadResult(AlmWriteResult result, Optional<String> storedName) {
    }

    /**
     * Attaches one file to one record: {@code POST {collection}/{id}/attachments}, multipart.
     *
     * <p>The body is built by hand, and each detail of it is a probe finding rather than a style:
     *
     * <ul>
     *   <li><strong>The {@code file} part is last</strong> (probe 6). PowerShell 7's {@code -Form}
     *       produced a body this server rejects; a library's part ordering is not something to
     *       depend on.
     *   <li><strong>The {@code filename} form part is what ALM stores</strong> (probe 40). Given a
     *       different name on the file part's own {@code Content-Disposition}, the form part wins;
     *       without a form part at all, ALM answers <strong>500</strong> "File name and content
     *       should be supplied". Both carry the same name here so the question never arises.
     *   <li>⚠️ <strong>{@code override-existing-attachment} is never sent.</strong> With it, a
     *       duplicate name <em>replaces the existing file's bytes in place</em>, under the same id,
     *       and answers 201 (probe 40) — another user's attachment silently overwritten. Without it
     *       ALM renames ({@code a.txt} → {@code a1.txt}), which loses nothing.
     *   <li>⚠️ <strong>An empty file is refused here.</strong> ALM answers a 0-byte upload with
     *       <strong>404</strong> {@code entity-not-found} naming an attachment id that does not
     *       exist (probe 40) — accurate about nothing, and indistinguishable from a deleted parent.
     * </ul>
     *
     * <p>A 5xx is {@code UNKNOWN} exactly as for any other write: the caller holds what identifies
     * the file (which ids existed before, and the size it sent) and resolves it with {@link #verify}.
     *
     * @param fileName the name to store. Refused if it could break out of a multipart header
     *                 (control characters, {@code "} or a backslash) — clean it before calling
     * @throws IllegalArgumentException for an empty file or an unsafe name; nothing is sent
     */
    public UploadResult upload(AlmProjectRef project, String collection, String id,
                               String fileName, byte[] content) {
        return upload(project, collection, id, fileName, content, false);
    }

    /**
     * As {@link #upload(AlmProjectRef, String, String, String, byte[])}, optionally filed as RICH CONTENT - an image
     * a memo embeds (P5). That adds the {@code ref-subtype=1} form part probes 5, 35 and 52 sent before the file
     * part; probe 52 showed such an upload is stored byte-identical.
     */
    public UploadResult upload(AlmProjectRef project, String collection, String id,
                               String fileName, byte[] content, boolean richContent) {
        policy.checkMethod("POST", project);
        requireId(id);
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException(
                    "the file is empty — ALM cannot store a 0-byte attachment");
        }
        requireHeaderSafeName(fileName);

        String boundary = "AltAlm" + UUID.randomUUID().toString().replace("-", "");
        byte[] body = multipart(boundary, fileName, content, richContent);
        Attempt attempt = attempt("POST", recordUrl(project, collection, id) + "/attachments",
                MediaType.parseMediaType("multipart/form-data; boundary=" + boundary), body);

        AlmWriteResult result = attempt.toResult(false);
        Optional<String> stored = result.outcome() == AlmWriteOutcome.COMMITTED
                ? fieldOf(attempt.body(), "name")
                : Optional.empty();
        return new UploadResult(result, stored);
    }

    /**
     * Removes one attachment: {@code DELETE {collection}/{id}/attachments/{attachmentId}?by-id=true}.
     *
     * <p>By id, never by name — names collide, and ALM's own renaming (probe 40) means the name a
     * caller remembers may not be the one stored. A second delete of the same id is a clean
     * <strong>404</strong>, so a retry after an {@code UNKNOWN} cannot remove a different file.
     */
    public AlmWriteResult deleteAttachment(AlmProjectRef project, String collection, String id,
                                           String attachmentId) {
        policy.checkMethod("DELETE", project);
        requireId(id);
        requireId(attachmentId);
        String url = recordUrl(project, collection, id) + "/attachments/"
                + URLEncoder.encode(attachmentId, StandardCharsets.UTF_8) + "?by-id=true";
        return attempt("DELETE", url, null, null).toResult(false);
    }

    /**
     * Resolves an {@code UNKNOWN} write by asking whether the row is actually there.
     *
     * <p>This is the other half of {@link AlmWriteOutcome#UNKNOWN} and the reason it is safe to
     * refuse to guess: the caller knows what identifies the row it just tried to write, and this
     * class does not.
     *
     * @param finder runs the identifying query and returns the id if the row exists. Given a
     *               <em>read</em>, so it does not re-enter the write path
     * @return the same result carrying {@link AlmWriteResult#verifiedId()} when the row was found.
     *         The outcome deliberately stays {@code UNKNOWN} — "the row exists" and "the write
     *         succeeded" are different claims, and only the first has evidence behind it.
     *         ⚠️ A finder that <em>throws</em> leaves the result exactly as it was — UNKNOWN and
     *         unresolved. The write has already been sent; a failed read about it says nothing
     *         about whether it committed, and letting the exception escape turned "we cannot tell"
     *         into a 400/500 that a client reads as "failed, retry" (P4a build plan, S1)
     */
    public AlmWriteResult verify(AlmWriteResult result, java.util.function.Supplier<Optional<String>> finder) {
        if (!result.needsVerification()) {
            return result;
        }
        try {
            return finder.get().map(result::verifiedAs).orElse(result);
        } catch (RuntimeException e) {
            // Class only: a read exception's message can carry the ALM host.
            LOG.warn("Verifying an UNKNOWN write failed ({}); it stays unresolved", e.getClass().getSimpleName());
            return result;
        }
    }

    // ------------------------------------------------------------------------------------------

    private AlmWriteResult send(AlmProjectRef project, String method, String url, AlmEntityBody body,
                                String collection) {
        Attempt first = attempt(method, url, body);
        if (first.outcome() != AlmWriteOutcome.UNKNOWN) {
            return first.toResult(false);
        }

        // The narrow probe-9 recovery, and only it: a 5xx whose body names a physical column that
        // metadata claims is neither required nor editable. Anything else 5xx stays UNKNOWN, because
        // re-sending a request that may already have committed is how duplicates get made.
        Optional<String> physical = AlmWriteRetry.missingRequiredPhysicalField(first.body());
        if (body == null || physical.isEmpty()
                || !AlmWriteRetry.isRetryableMissingField(first.status(), first.body())) {
            return first.toResult(false);
        }

        Optional<AlmFieldResolver.Resolved> resolved =
                fieldResolver.byPhysicalName(project, entityTypeOf(body, collection), physical.get());
        if (resolved.isEmpty()) {
            // Metadata cannot name the column the server is asking for. Guessing a logical name here
            // would turn one clear failure into an unrelated one; the original error is more useful.
            return first.toResult(false);
        }

        // set() keeps a re-set field's original position, so adding one cannot disturb the order
        // that made the first attempt legal.
        body.set(resolved.get().logicalName(), resolved.get().defaultValue());
        return attempt(method, url, body).toResult(true);
    }

    private Attempt attempt(String method, String url, AlmEntityBody body) {
        return body == null
                ? attempt(method, url, null, null)
                : attempt(method, url, MediaType.APPLICATION_JSON, body.toJson());
    }

    /** One request. {@code payload} is a JSON string or raw bytes; null sends no body. */
    private Attempt attempt(String method, String url, MediaType contentType, Object payload) {
        AlmSession session;
        try {
            session = pool.borrow(borrowTimeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for an ALM session", e);
        }
        try {
            RestClient.RequestBodySpec spec = http.method(org.springframework.http.HttpMethod.valueOf(method))
                    .uri(URI.create(url))
                    .header(HttpHeaders.COOKIE, session.cookieHeader())
                    // Missing on a non-GET, ALM answers 401 — which looks like an expired session
                    // and is not one. Probe 13.
                    .header("X-XSRF-TOKEN", session.xsrfToken())
                    // A wrong or absent Accept returns a branded HTML error page rather than JSON.
                    .accept(MediaType.APPLICATION_JSON);

            if (payload != null) {
                spec = spec.contentType(contentType).body(payload);
            }

            ResponseEntity<String> response;
            try {
                response = spec.retrieve()
                        // Never throw on status: a 5xx here is data, not an exception. Letting
                        // RestClient throw would erase the difference between "rejected" and "may
                        // have committed", which is the one distinction this class is built around.
                        .onStatus(status -> true, (req, res) -> { })
                        .toEntity(String.class);
            } catch (RestClientException e) {
                // A timeout or dropped connection AFTER the request may have been sent: the server
                // may have committed it. That is UNKNOWN, never an exception a caller reads as
                // "failed, retry". Connect failures land here too — conservatively, at the cost of
                // one verify that finds nothing. The message is not echoed: it can carry the host.
                // The session's connection state is unknown, so it is dropped, not pooled.
                LOG.warn("{} {} failed in transport ({}); outcome UNKNOWN", method, pathOf(url),
                        e.getClass().getSimpleName());
                dropSession(session);
                session = null;
                errors.record(AlmUpstreamErrors.Kind.WRITE_UNKNOWN, 0);
                return Attempt.transport(e.getClass().getSimpleName());
            }

            int status = response.getStatusCode().value();
            if (AlmDeadSession.answered(status, response.getBody())) {
                // The session is dead (or was refused) — returning it to the pool would hand the
                // next caller the same 401 (or 403 "Token invalid", AlmDeadSession). Dropped without
                // logout: logout ends the shared authentication, every pooled session with it (probe
                // 13). Nothing is retried; the refusal is REJECTED and the caller decides.
                dropSession(session);
                session = null;
            }
            if (status >= 500) {
                errors.record(AlmUpstreamErrors.Kind.WRITE_UNKNOWN, status);
            }
            return new Attempt(status, response.getBody(), null);
        } finally {
            if (session != null) {
                pool.release(session);
            }
        }
    }

    private void dropSession(AlmSession session) {
        try {
            pool.drop(session);
        } catch (RuntimeException ignored) {
            // Dropping is bookkeeping; it must never replace the outcome being reported.
        }
    }

    /** The path only — never the host — for a log line. */
    private static String pathOf(String url) {
        try {
            return URI.create(url).getRawPath();
        } catch (IllegalArgumentException e) {
            return "?";
        }
    }

    /**
     * One request/response pair, before it becomes a result.
     *
     * <p>Kept separate from {@link AlmWriteResult} so the retry can look at a raw status and body
     * without a half-built result existing that something might return by mistake.
     */
    private record Attempt(int status, String body, String transportError) {

        /** No response at all: the request may or may not have reached ALM. */
        static Attempt transport(String exceptionClass) {
            return new Attempt(-1, null, exceptionClass);
        }

        AlmWriteOutcome outcome() {
            return transportError != null ? AlmWriteOutcome.UNKNOWN : AlmWriteOutcome.fromStatus(status);
        }

        AlmWriteResult toResult(boolean retried) {
            if (transportError != null) {
                return AlmWriteResult.unknown("transport", transportError, retried);
            }
            AlmWriteOutcome result = outcome();
            if (result == AlmWriteOutcome.COMMITTED) {
                return AlmWriteResult.committed(fieldOf(body, "id").orElse(null), retried);
            }
            String errorId = jsonText(body, "Id");
            if (status == 401 && (errorId == null || errorId.isBlank())) {
                errorId = "session-expired"; // the session was dropped; see attempt()
            }
            String errorTitle = jsonText(body, "Title");
            // A 5xx is UNKNOWN unless a probe has shown that this particular refusal stores
            // nothing — see AlmKnownRefusals for why that list needs evidence per entry.
            if (result == AlmWriteOutcome.UNKNOWN && AlmKnownRefusals.committedNothing(errorTitle)) {
                return AlmWriteResult.rejected(errorId, errorTitle, retried);
            }
            return result == AlmWriteOutcome.REJECTED
                    ? AlmWriteResult.rejected(errorId, errorTitle, retried)
                    : AlmWriteResult.unknown(errorId, errorTitle, retried);
        }
    }

    /**
     * Pulls one field ({@code id}, or an upload's stored {@code name}) out of a written entity's
     * response.
     *
     * <p>A DELETE returns no entity, and a write's response is a single entity rather than the
     * {@code entities[]} envelope reads use — hence a small dedicated reader rather than
     * {@code AlmEntityParser}, which is built for pages and would reject this shape.
     */
    private static Optional<String> fieldOf(String responseBody, String name) {
        if (responseBody == null || responseBody.isBlank()) {
            return Optional.empty();
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(responseBody);
        } catch (RuntimeException e) {
            // A 2xx with an unparseable body: the write worked, we just cannot name the row. Better
            // to report a committed write with no id than to turn a success into an exception.
            return Optional.empty();
        }
        for (JsonNode field : root.path("Fields")) {
            if (name.equals(field.path("Name").asString(""))) {
                JsonNode value = field.path("values").path(0).path("value");
                String id = value.asString("");
                return id.isBlank() ? Optional.empty() : Optional.of(id);
            }
        }
        // A favorite answers its own flat shape, {"id":1001,..} (probe 57), not an entity's Fields.
        JsonNode flat = root.path(name);
        String value = flat.isValueNode() ? flat.asString("") : "";
        return value.isBlank() ? Optional.empty() : Optional.of(value);
    }

    /** Reads one top-level string out of a {@code QCRestException} body, tolerating any other shape. */
    private static String jsonText(String responseBody, String key) {
        if (responseBody == null || responseBody.isBlank()) {
            return "";
        }
        try {
            return MAPPER.readTree(responseBody).path(key).asString("");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * The entity type to resolve a physical column against.
     *
     * <p>{@link AlmEntityBody} knows its own type but does not expose it, and the collection name is
     * not reliably the entity name ({@code requirements} → {@code requirement}, but
     * {@code design-steps} → {@code design-step} only by luck of pluralisation). Parsed back out of
     * the body's JSON so the authority stays the body itself, with the collection as a fallback.
     */
    private static String entityTypeOf(AlmEntityBody body, String collection) {
        try {
            String type = MAPPER.readTree(body.toJson()).path("Type").asString("");
            if (!type.isBlank()) {
                return type;
            }
        } catch (RuntimeException e) {
            // fall through to the collection-derived guess
        }
        return collection.endsWith("s") ? collection.substring(0, collection.length() - 1) : collection;
    }

    private String collectionUrl(AlmProjectRef project, String collection) {
        return project.restBase(credentials.baseUrl())
                + "/" + URLEncoder.encode(collection, StandardCharsets.UTF_8);
    }

    private String recordUrl(AlmProjectRef project, String collection, String id) {
        return collectionUrl(project, collection)
                + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8);
    }

    /**
     * The multipart body, byte for byte: the {@code filename} form part, then the {@code file} part
     * <strong>last</strong> (probe 6). CRLF throughout; names written as UTF-8, which is what
     * round-tripped non-ASCII names exactly in probe 40.
     *
     * <p>The part's own {@code Content-Type} is {@code application/octet-stream} whatever the file
     * is: the browser's claim about it is not evidence, and ALM derives the type it reports from the
     * file extension anyway (probe 35).
     */
    static byte[] multipart(String boundary, String fileName, byte[] content) {
        return multipart(boundary, fileName, content, false);
    }

    static byte[] multipart(String boundary, String fileName, byte[] content, boolean richContent) {
        byte[] marker = ("--" + boundary).getBytes(StandardCharsets.US_ASCII);
        if (indexOf(content, marker) >= 0) {
            // A random 128-bit boundary inside the file will not happen by accident, and if it did
            // the server would split the file at it. Refusing costs nothing.
            throw new IllegalStateException("multipart boundary collides with the file content");
        }
        String crlf = "\r\n";
        String head = "--" + boundary + crlf
                + "Content-Disposition: form-data; name=\"filename\"" + crlf + crlf
                + fileName + crlf
                + (richContent
                        ? "--" + boundary + crlf + "Content-Disposition: form-data; name=\"ref-subtype\"" + crlf + crlf
                                + "1" + crlf
                        : "")
                + "--" + boundary + crlf
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\""
                + crlf
                + "Content-Type: application/octet-stream" + crlf + crlf;
        String tail = crlf + "--" + boundary + "--" + crlf;

        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 512);
        out.writeBytes(head.getBytes(StandardCharsets.UTF_8));
        out.writeBytes(content);
        out.writeBytes(tail.getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /**
     * Refuses a name that could end the quoted string or the header line it is written into.
     *
     * <p>A last line, not the cleaning step: the caller is expected to have replaced these already,
     * and to tell the user it did. Refusing here rather than silently rewriting keeps the name this
     * class sends and the name the caller reports the same name.
     */
    private static void requireHeaderSafeName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("a file name is required");
        }
        if (fileName.chars().anyMatch(c -> c < 0x20 || c == 0x7F || c == '"' || c == '\\')) {
            throw new IllegalArgumentException(
                    "the file name contains a control character, quote or backslash");
        }
    }

    private static void requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("a record id is required");
        }
        // ⚠️ -1 is the tree ROOT SENTINEL, not a row. Writing against it returns
        // 500 "Entity with key '-1' does not exist in table 'REQ'" (probe 27), which reads like a
        // server fault rather than the caller's mistake it is.
        if ("-1".equals(id.trim())) {
            throw new IllegalArgumentException(
                    "id -1 is the tree root sentinel, not a record — it cannot be written to");
        }
    }
}
