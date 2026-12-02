package ai.surgeone.altalm.bff.alm.read;

import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.session.AlmDeadSession;
import ai.surgeone.altalm.bff.alm.session.AlmSession;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Reads attachments — the list, and the bytes. <strong>Reads only</strong>, for the same reason
 * {@link AlmEntityClient} is: one API key reaches nine projects and eight of them are other teams'.
 *
 * <p>Writing one is {@code AlmWriteClient.upload}'s job, not this class's: every write goes through
 * the write client (see {@code ApiIsReadOnlyTest}), and an upload's hand-built multipart body is one
 * of the hazards it exists to hold in one place (probes 6 and 40).
 *
 * <h2>⚠️ The trap this class exists to contain</h2>
 *
 * <p>Probe 35: a {@code GET} on an attachment member returns <strong>entity metadata</strong> under
 * a wildcard Accept ({@code &#42;/&#42;}) <em>and</em> under {@code application/json} — HTTP 200, a
 * well-formed JSON document, and not the file. Only a byte comparison catches it; anything checking
 * the status code sees success. <strong>{@code application/octet-stream} is what returns the
 * bytes</strong>, and asking for the file's actual type ({@code image/png}) is a
 * <strong>406</strong>. So the Accept header here is a correctness requirement, not a formality,
 * and it is generic on purpose.
 *
 * <p>ALM does report the real media type on the way back, so nothing has to guess one from the file
 * extension. ⚠️ It appends {@code ;charset=utf-8} to binary types, which is meaningless and must not
 * be propagated — {@link AlmAttachment#mediaType()} strips parameters.
 *
 * <p>Members are addressed by {@code ?by-id=true} rather than by filename. A name can collide,
 * contain a slash, or need escaping this class would then own; an id has none of those properties.
 */
public final class AlmAttachmentClient {

    /** One attachment's metadata, as the list endpoint reports it. */
    public record AlmAttachment(String id, String name, String description, long size,
                                String mediaType) {
    }

    /**
     * An attachment's bytes, with the media type ALM reported for them.
     *
     * <p>⚠️ {@code mediaType} is ALM's claim about a file somebody uploaded, not a fact — it is
     * carried so a caller can *decide* with it, never so a caller can echo it into a response
     * header. Deciding what is safe to serve is {@code AttachmentController}'s job.
     */
    public record AlmAttachmentBytes(byte[] bytes, String mediaType, String fileName) {
    }

    private final RestClient http;
    private final AlmCredentials credentials;
    private final AlmSessionPool pool;
    private final AlmAccessPolicy policy;
    private final AlmReadRetry retry;
    private final Duration borrowTimeout;

    public AlmAttachmentClient(RestClient http, AlmCredentials credentials, AlmSessionPool pool,
                               AlmAccessPolicy policy, AlmReadRetry retry, Duration borrowTimeout) {
        this.http = http;
        this.credentials = credentials;
        this.pool = pool;
        this.policy = policy;
        this.retry = retry;
        this.borrowTimeout = borrowTimeout;
    }

    /**
     * The attachments filed against one record.
     *
     * @return an empty list for a record with none, which is the ordinary case and not an error
     */
    public List<AlmAttachment> list(AlmProjectRef project, String collection, String id) {
        policy.checkMethod("GET", project);

        String url = memberBase(project, collection, id)
                + "?fields=id,name,description,file-size,ref-subtype&page-size=200";

        AlmEntityPage page = retry.call(() -> AlmEntityParser.parsePage(getJson(url)));
        return page.entities().stream()
                .map(e -> new AlmAttachment(
                        e.first("id").orElse(""),
                        e.first("name").orElse(""),
                        e.first("description").orElse(""),
                        parseSize(e.first("file-size").orElse("")),
                        ""))
                .filter(a -> !a.id().isBlank())
                .toList();
    }

    /**
     * One attachment's bytes.
     *
     * <p>⚠️ {@code Accept: application/octet-stream}, always. See the class javadoc: the obvious
     * headers return a 200 carrying metadata instead of the file, and the specific one returns 406.
     *
     * <p>⚠️ <strong>ALM sends no filename with the bytes.</strong> Verified live: the byte response
     * carries a media type and no {@code Content-Disposition} at all, so a caller that trusts the
     * response headers for a name has none — and the download lands as {@code attachment-8}, with no
     * extension, which on Windows means no application association either. The name is therefore
     * looked up from the list, at the cost of one extra GET, and only when the headers really are
     * silent. Guessing a name from the id would produce exactly the unusable file this avoids.
     */
    public AlmAttachmentBytes content(AlmProjectRef project, String collection, String id,
                                      String attachmentId) {
        AlmAttachmentBytes fetched = fetchContent(project, collection, id, attachmentId);
        if (!fetched.fileName().isBlank()) {
            return fetched;
        }
        String name = list(project, collection, id).stream()
                .filter(a -> a.id().equals(attachmentId))
                .map(AlmAttachment::name)
                .findFirst()
                .orElse("");
        return name.isBlank()
                ? fetched
                : new AlmAttachmentBytes(fetched.bytes(), fetched.mediaType(), name);
    }

    private AlmAttachmentBytes fetchContent(AlmProjectRef project, String collection, String id,
                                            String attachmentId) {
        policy.checkMethod("GET", project);

        String url = memberBase(project, collection, id)
                + "/" + URLEncoder.encode(attachmentId, StandardCharsets.UTF_8)
                + "?by-id=true";

        return retry.call(() -> {
            AlmSession session = borrow();
            boolean dead = false;
            try {
                ResponseEntity<byte[]> response = http.get()
                        .uri(AlmEntityClient.almUri(url))
                        .header(HttpHeaders.COOKIE, session.cookieHeader())
                        .accept(MediaType.APPLICATION_OCTET_STREAM)
                        .retrieve()
                        .onStatus(status -> true, (req, res) -> { })
                        .toEntity(byte[].class);

                int status = response.getStatusCode().value();
                if (status == 401 || status == 403) {
                    // The body is the file's bytes on success; on a refusal it is ALM's error text.
                    String text = response.getBody() == null ? ""
                            : new String(response.getBody(), StandardCharsets.UTF_8);
                    if (AlmDeadSession.answered(status, text)) {
                        dead = true;
                        pool.drop(session);
                        throw new AlmReadRetry.StaleSession(status);
                    }
                }
                if (status >= 500) {
                    throw new AlmReadRetry.Transient5xx(status);
                }
                if (status >= 400) {
                    throw new IllegalArgumentException(
                            "ALM refused the attachment read (HTTP " + status + ")");
                }
                byte[] body = response.getBody() == null ? new byte[0] : response.getBody();
                return new AlmAttachmentBytes(body,
                        mediaTypeOf(response.getHeaders()),
                        fileNameOf(response.getHeaders()));
            } finally {
                if (!dead) {
                    pool.release(session);
                }
            }
        });
    }

    // ==========================================================================================

    /**
     * The address a memo uses to embed one of this record's attachments (P5): ALM's absolute REST URL, whose
     * last segment is the stored name, percent-encoded (probe 37 - a relative src is stripped by ALM, and the
     * read path resolves the image by that decoded last segment). No request is made.
     */
    public String memoSrc(AlmProjectRef project, String collection, String id, String storedName) {
        policy.checkMethod("GET", project);
        return memberBase(project, collection, id) + "/"
                // URLEncoder is form encoding: a space would become '+', which a path does not decode.
                + URLEncoder.encode(storedName, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String memberBase(AlmProjectRef project, String collection, String id) {
        return project.restBase(credentials.baseUrl())
                + "/" + URLEncoder.encode(collection, StandardCharsets.UTF_8)
                + "/" + URLEncoder.encode(id, StandardCharsets.UTF_8)
                + "/attachments";
    }

    private String getJson(String url) {
        AlmSession session = borrow();
        boolean dead = false;
        try {
            ResponseEntity<String> response = http.get()
                    .uri(AlmEntityClient.almUri(url))
                    .header(HttpHeaders.COOKIE, session.cookieHeader())
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .onStatus(status -> true, (req, res) -> { })
                    .toEntity(String.class);

            int status = response.getStatusCode().value();
            if (AlmDeadSession.answered(status, response.getBody())) {
                dead = true;
                pool.drop(session);
                throw new AlmReadRetry.StaleSession(status);
            }
            if (status >= 500) {
                throw new AlmReadRetry.Transient5xx(status);
            }
            if (status >= 400) {
                throw new IllegalArgumentException(
                        "ALM refused the attachment list (HTTP " + status + ")");
            }
            return response.getBody();
        } finally {
            if (!dead) {
                pool.release(session);
            }
        }
    }

    private AlmSession borrow() {
        try {
            return pool.borrow(borrowTimeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for an ALM session", e);
        }
    }

    /**
     * ALM's media type with its parameters stripped.
     *
     * <p>⚠️ It appends {@code ;charset=utf-8} to binary content types, which is nonsense for a PNG
     * and would be nonsense to pass on. Empty when absent — an absent claim must not become a
     * guessed one.
     */
    private static String mediaTypeOf(HttpHeaders headers) {
        return Optional.ofNullable(headers.getFirst(HttpHeaders.CONTENT_TYPE))
                .map(value -> {
                    int semicolon = value.indexOf(';');
                    return (semicolon < 0 ? value : value.substring(0, semicolon)).trim();
                })
                .orElse("");
    }

    /** The filename ALM reports, or empty. Never trusted for a response header without sanitising. */
    private static String fileNameOf(HttpHeaders headers) {
        String disposition = headers.getFirst(HttpHeaders.CONTENT_DISPOSITION);
        if (disposition == null) {
            return "";
        }
        int at = disposition.toLowerCase().indexOf("filename=");
        if (at < 0) {
            return "";
        }
        String value = disposition.substring(at + "filename=".length()).trim();
        if (value.startsWith("\"")) {
            int close = value.indexOf('"', 1);
            return close < 0 ? "" : value.substring(1, close);
        }
        int semicolon = value.indexOf(';');
        return (semicolon < 0 ? value : value.substring(0, semicolon)).trim();
    }

    /** A non-numeric or absent size is 0 rather than an exception — it is a display detail. */
    private static long parseSize(String raw) {
        try {
            return raw == null || raw.isBlank() ? 0L : Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
