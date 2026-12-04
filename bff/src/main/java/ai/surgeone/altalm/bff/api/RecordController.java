package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.write.AlmStaleWriteGuard;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The write half of the SPA's API — and the only controller in this package that has one.
 *
 * <p>Kept apart from {@link GridController} deliberately. That class's javadoc says every mapping on
 * it is a {@code @GetMapping} and that this is load-bearing; the way to keep that true once writes
 * exist is a separate, obviously-named controller rather than a mixed one whose read-only claim
 * quietly stops holding.
 *
 * <p>Everything here reaches ALM through {@code AlmWriteClient}, via {@link RecordService} (or
 * {@link AttachmentService}, for files). That is
 * asserted by {@code ApiIsReadOnlyTest}, which fails the build on a write mapping that cannot — the
 * one place the sandbox rule, the canonical field order, the 5xx-is-UNKNOWN rule and the single
 * missing-required-field retry are all enforced together.
 *
 * <h2>Status codes, and the one that needs explaining</h2>
 *
 * <ul>
 *   <li>{@code 201}/{@code 200} — committed.
 *   <li>{@code 422} — refused by {@link AlmWriteValidator} before anything left the BFF. The body
 *       carries every problem, not the first one.
 *   <li>{@code 400} — ALM refused it. The body carries ALM's own error id.
 *   <li>{@code 409} — the record changed since the caller read it ({@link AlmStaleWriteGuard}).
 *   <li>{@code 502} — <strong>the outcome is unknown</strong>. ALM returned a server error and a
 *       follow-up query could not establish whether the row exists. ⚠️ The status describes what the
 *       upstream did, <em>not</em> what happened to the row: the write may well have committed. The
 *       response body is the authority, and it says {@code "outcome": "UNKNOWN"} for exactly that
 *       reason. A client that treats 502 as "it failed, retry" will create duplicates.
 * </ul>
 *
 * <p>An {@code UNKNOWN} that verification <em>did</em> resolve returns {@code 200} with the outcome
 * still reported as {@code UNKNOWN}: the caller can proceed, and the body preserves the distinction
 * between "the row is there" and "the write succeeded".
 */
@RestController
@RequestMapping("/api/records")
public class RecordController {

    private final RecordService records;
    private final LinkService links;
    private final AttachmentService attachments;
    private final ParameterService parameters;
    private final RbtService rbt;
    private final RunService runs;
    private final InstanceService instances;
    private final VersionControlService versionControl;
    private final FavoritesService favorites;
    private final DuplicateService duplicates;
    private final AlmCredentials credentials;

    public RecordController(RecordService records, LinkService links, AttachmentService attachments,
                            ParameterService parameters, RbtService rbt, RunService runs,
                            InstanceService instances, VersionControlService versionControl,
                            FavoritesService favorites, DuplicateService duplicates, AlmCredentials credentials) {
        this.records = records;
        this.links = links;
        this.attachments = attachments;
        this.parameters = parameters;
        this.rbt = rbt;
        this.runs = runs;
        this.instances = instances;
        this.versionControl = versionControl;
        this.favorites = favorites;
        this.duplicates = duplicates;
        this.credentials = credentials;
    }

    /**
     * Risk-based testing's "Analyze and Apply to Children" (#18) on one analysis requirement: computes
     * afresh — never from a preview the caller sends back — and writes each analyzed requirement's testing
     * level, time, date and "based on". 200 with one outcome per write; when the analysis is unavailable
     * (not an analysis type, own settings, no exported policy) nothing is written and the reason is in the body.
     */
    @PostMapping("/requirements/{id}/rbt-analysis")
    public ResponseEntity<RbtService.ApplyResult> applyRiskAnalysis(@PathVariable String id,
                                                                    @RequestParam(required = false) String project) {
        return ResponseEntity.ok(rbt.apply(resolve(project), id));
    }

    /**
     * Starts a manual run of a test instance (P3): one status PUT on the instance, which makes ALM synthesize a
     * run (probe 6). 201 with {@code id} = the new run's id. ⚠️ Every call creates another run (probe 49) — the
     * verdict afterwards is a PUT on {@code runs/{id}}, never another call here.
     */
    @PostMapping("/test-instances/{id}/runs")
    public ResponseEntity<WriteDto.WriteResponse> startRun(@PathVariable String id,
                                                           @RequestParam(required = false) String project) {
        return respond(runs.start(resolve(project), id), HttpStatus.CREATED);
    }

    /**
     * Adds one test to a test set as a new test instance (P3). 201 with the instance's id. The instance type is
     * derived from the test's; a test whose type the project has no instance type for is a 400, not a guess.
     */
    @PostMapping("/test-sets/{id}/instances")
    public ResponseEntity<WriteDto.WriteResponse> addInstance(@PathVariable String id,
                                                              @RequestParam(required = false) String project,
                                                              @RequestBody WriteDto.InstanceRequest request) {
        return respond(instances.add(resolve(project), id, request.testId()), HttpStatus.CREATED);
    }

    /**
     * Duplicates one record beside the original (ALM's Copy/Paste): "{name} (copy)", plus a test's parameters and
     * design steps. The status follows the copy's OWN create, exactly as a plain create would answer; the body also
     * counts the children copied and failed, which a partial copy must show rather than hide.
     */
    @PostMapping("/{collection}/{id}/duplicate")
    public ResponseEntity<DuplicateService.Result> duplicate(@PathVariable String collection, @PathVariable String id,
                                                             @RequestParam(required = false) String project) {
        DuplicateService.Result result = duplicates.duplicate(resolve(project), collection, id);
        ResponseEntity<WriteDto.WriteResponse> status = respond(result.record(), HttpStatus.CREATED);
        return ResponseEntity.status(status.getStatusCode()).body(result);
    }

    @ExceptionHandler(java.util.NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> missing(java.util.NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "not-found", "detail", e.getMessage()));
    }

    /** Creates one record. 201 on a committed write. */
    @PostMapping("/{collection}")
    public ResponseEntity<WriteDto.WriteResponse> create(@PathVariable String collection,
                                                         @RequestParam(required = false) String project,
                                                         @RequestBody WriteDto.CreateRequest request) {
        WriteDto.WriteResponse response =
                records.create(resolve(project), collection, fieldsOf(request.fields()));
        return respond(response, HttpStatus.CREATED);
    }

    /**
     * Updates one record.
     *
     * <p>⚠️ Not a patch-by-omission safety net: a field present in the body is <em>replaced</em>,
     * memo fields included. Adding a comment through here would delete the record's comment history,
     * which is why {@link #comment} exists as a separate route rather than as a convention.
     */
    @PutMapping("/{collection}/{id}")
    public ResponseEntity<WriteDto.WriteResponse> update(@PathVariable String collection,
                                                         @PathVariable String id,
                                                         @RequestParam(required = false) String project,
                                                         @RequestBody WriteDto.UpdateRequest request) {
        WriteDto.WriteResponse response = records.update(resolve(project), collection, id,
                fieldsOf(request.fields()), fieldsOf(request.expectedValues()));
        return respond(response, HttpStatus.OK);
    }

    /**
     * Deletes one record.
     *
     * <p>⚠️ No cascade. Deleting a folder does not delete what is inside it (probe 8), and ALM
     * reports no such thing — a caller clearing a subtree works bottom-up or leaves rows nothing
     * lists.
     */
    @DeleteMapping("/{collection}/{id}")
    public ResponseEntity<WriteDto.WriteResponse> delete(@PathVariable String collection,
                                                         @PathVariable String id,
                                                         @RequestParam(required = false) String project) {
        return respond(records.delete(resolve(project), collection, id), HttpStatus.OK);
    }

    /**
     * Adds a comment, preserving the ones already there.
     *
     * <p>A route of its own because the obvious implementation — PUT the new text into the comment
     * field — destroys every earlier comment, including ones written in the stock client, and answers
     * HTTP 200 (probe 30). Read-modify-write happens server-side so there is one implementation to be
     * right rather than one per caller.
     */
    @PostMapping("/{collection}/{id}/comments")
    public ResponseEntity<WriteDto.WriteResponse> comment(@PathVariable String collection,
                                                          @PathVariable String id,
                                                          @RequestParam(required = false) String project,
                                                          @RequestBody WriteDto.CommentRequest request) {
        if (request.comment() == null || request.comment().isBlank()) {
            throw new IllegalArgumentException("a comment is required");
        }
        // ⚠️ The author is whatever the caller says it is, and cannot be anything better yet. Every
        // write goes out under one service-account API key (ADR 0004), so ALM's own identity for
        // this record is the same for all users and says nothing about who typed the comment.
        // Alt-ALM's app-level user model is what will eventually supply this; until then the banner
        // carries a claim, not an authenticated identity, and the fallback says so plainly rather
        // than borrowing the service account's name and implying otherwise.
        String author = request.author() == null || request.author().isBlank()
                ? "Alt-ALM"
                : request.author();
        WriteDto.WriteResponse response = records.comment(resolve(project), collection, id, author,
                request.comment(), Optional.ofNullable(request.expectedThread()));
        return respond(response, HttpStatus.OK);
    }

    /**
     * Links this record to another one, through a table of one of its related tabs.
     *
     * <p>The route names a <strong>tab and table</strong> rather than a link collection, and that is
     * the security shape rather than a convenience: the collection and the two field names come back
     * from the same metadata that built the strip, so the only links creatable here are the ones the
     * client was shown. See {@link LinkService}.
     *
     * <p>Removing a link needs no route of its own — a link row has an id, so it is
     * {@link #delete} on the link collection.
     */
    @PostMapping("/{collection}/{id}/links/{tabKey}/{tableKey}")
    public ResponseEntity<WriteDto.WriteResponse> link(@PathVariable String collection,
                                                       @PathVariable String id,
                                                       @PathVariable String tabKey,
                                                       @PathVariable String tableKey,
                                                       @RequestParam(required = false) String project,
                                                       @RequestBody WriteDto.LinkRequest request) {
        WriteDto.WriteResponse response = links.link(resolve(project), collection, id, tabKey,
                tableKey, request == null ? null : request.targetId());
        return respond(response, HttpStatus.CREATED);
    }

    /**
     * Attaches a file to this record. 201 on a committed upload.
     *
     * <p>Here rather than on {@code AttachmentController} for the same reason this class exists:
     * that controller serves bytes and has no write mapping, and keeping it that way keeps its
     * read-only character a fact rather than a history.
     *
     * <p>⚠️ <strong>Read the response's {@code detail} for the stored name.</strong> ALM renames a
     * duplicate rather than refusing it ({@code a.txt} → {@code a1.txt}, probe 40), so the name sent
     * is not necessarily the name stored. A second upload after an {@code UNKNOWN} is not a retry —
     * it is a second file.
     */
    @PostMapping("/{collection}/{id}/attachments")
    public ResponseEntity<WriteDto.WriteResponse> attach(@PathVariable String collection,
                                                         @PathVariable String id,
                                                         @RequestParam(required = false) String project,
                                                         @RequestPart("file") MultipartFile file)
            throws IOException {
        WriteDto.WriteResponse response = attachments.upload(resolve(project), collection, id,
                file.getOriginalFilename(), file.getBytes());
        return respond(response, HttpStatus.CREATED);
    }

    /**
     * Check-out, check-in or undo-check-out of a version-controlled record (P6, #177): {@link VersionControlService}.
     * Body: {@code {"comment": "..."}} or nothing.
     */
    @PostMapping("/{collection}/{id}/versions/{operation}")
    public ResponseEntity<WriteDto.WriteResponse> versionControl(@PathVariable String collection,
                                                                 @PathVariable String id,
                                                                 @PathVariable String operation,
                                                                 @RequestParam(required = false) String project,
                                                                 @RequestBody(required = false) Map<String, String> body) {
        WriteDto.WriteResponse response = versionControl.apply(resolve(project), collection, id, operation,
                body == null ? null : body.get("comment"));
        return respond(response, HttpStatus.OK);
    }

    /**
     * Saves the grid's view as a new public ALM favorite (P6, #117/#160, probe 57): {@link FavoritesService#save}.
     * Body: {@code {"name", "filters", "sort", "desc", "columns"}}. 201 on a committed write.
     */
    @PostMapping("/{collection}/favorites")
    public ResponseEntity<WriteDto.WriteResponse> saveFavorite(@PathVariable String collection,
                                                               @RequestParam(required = false) String project,
                                                               @RequestBody FavoritesService.SaveRequest body) {
        return respond(favorites.save(resolve(project), collection, body), HttpStatus.CREATED);
    }

    /**
     * Files an image for a memo to embed (P5): {@link AttachmentService#uploadMemoImage}. 201 on a committed
     * write; the response's {@code id} is the attachment's, and {@code GET /api/attachments/.../memo-src} turns
     * it into the address the memo stores.
     */
    @PostMapping("/{collection}/{id}/memo-images")
    public ResponseEntity<WriteDto.WriteResponse> memoImage(@PathVariable String collection,
                                                            @PathVariable String id,
                                                            @RequestParam(required = false) String project,
                                                            @RequestPart("file") MultipartFile file)
            throws IOException {
        WriteDto.WriteResponse response = attachments.uploadMemoImage(resolve(project), collection, id,
                file.getOriginalFilename(), file.getBytes());
        return respond(response, HttpStatus.CREATED);
    }

    /**
     * Adds a parameter to a test. 201 on a committed write.
     *
     * <p>A route of its own because the create body is ALM knowledge the SPA should not hold — see
     * {@link ParameterService}. Editing one is {@link #editParameter}; removing one is
     * {@link #delete} on {@code test-parameters}, like any row with an id.
     *
     * <p>⚠️ A duplicate name — case-insensitively — is a 400 {@code REJECTED} carrying ALM's message,
     * not a 502: probe 41 showed ALM's 500 for it stores nothing.
     */
    @PostMapping("/tests/{id}/parameters")
    public ResponseEntity<WriteDto.WriteResponse> addParameter(@PathVariable String id,
                                                               @RequestParam(required = false) String project,
                                                               @RequestBody WriteDto.ParameterRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("a parameter is required");
        }
        WriteDto.WriteResponse response = parameters.create(resolve(project), id, request.name(),
                request.description(), request.defaultValue());
        return respond(response, HttpStatus.CREATED);
    }

    /**
     * Edits a test's parameter in place — name, description, default value. 200 on a committed write.
     *
     * <p>Plain text, like {@link #addParameter}; see {@link ParameterService#update}. A rename onto a
     * name the test already has is a 400 {@code REJECTED} (probe 41: ALM's 500 changes nothing).
     */
    @PutMapping("/tests/{testId}/parameters/{parameterId}")
    public ResponseEntity<WriteDto.WriteResponse> editParameter(@PathVariable String testId,
                                                                @PathVariable String parameterId,
                                                                @RequestParam(required = false) String project,
                                                                @RequestBody WriteDto.ParameterUpdateRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("a parameter edit is required");
        }
        WriteDto.WriteResponse response = parameters.update(resolve(project), testId, parameterId,
                request.name(), request.description(), request.defaultValue(),
                fieldsOf(request.expectedValues()));
        return respond(response, HttpStatus.OK);
    }

    /** Removes one attachment from this record, by the attachment's id. */
    @DeleteMapping("/{collection}/{id}/attachments/{attachmentId}")
    public ResponseEntity<WriteDto.WriteResponse> detach(@PathVariable String collection,
                                                         @PathVariable String id,
                                                         @PathVariable String attachmentId,
                                                         @RequestParam(required = false) String project) {
        return respond(attachments.delete(resolve(project), collection, id, attachmentId),
                HttpStatus.OK);
    }

    /**
     * The comment field's name for this collection, or 404 when it has none.
     *
     * <p>Read-only, and here rather than on {@link GridController} because it answers a question only
     * the write path raises: whether to offer a comment box at all. The name is per entity and does
     * not track the physical column — a requirement's is {@code comments}, a defect's is
     * {@code dev-comments} (probe 30) — so it is discovered, never assumed.
     */
    @GetMapping("/{collection}/comment-field")
    public ResponseEntity<Map<String, String>> commentField(@PathVariable String collection,
                                                            @RequestParam(required = false) String project) {
        return records.commentField(resolve(project), collection)
                .map(field -> ResponseEntity.ok(Map.of("field", field)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    // ==========================================================================================

    private static ResponseEntity<WriteDto.WriteResponse> respond(WriteDto.WriteResponse response,
                                                                  HttpStatus onCommitted) {
        if ("REJECTED".equals(response.outcome())) {
            return ResponseEntity.badRequest().body(response);
        }
        if (response.isUnresolvedUnknown()) {
            // ⚠️ 502 says the upstream failed. It does NOT say the row is unwritten — see the class
            // javadoc. The body's outcome is what a client must branch on.
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(response);
        }
        return ResponseEntity.status(onCommitted).body(response);
    }

    /**
     * Normalises the request's field map into the one shape everything below it uses.
     *
     * <p>A JSON value arrives as a string or as an array of strings — see {@code CreateRequest} —
     * and this is the single place that difference is resolved. Below here every field is a list,
     * matching ALM's own model, where {@code values} is an array on <em>every</em> field rather than
     * only on the multi-value ones.
     *
     * <p>⚠️ A non-string element is refused rather than coerced. {@code toString()} on a number
     * would quietly turn {@code 1005} into {@code "1005"} and {@code 1005.0} into {@code "1005.0"},
     * and the second is a value ALM rejects with a message about the field rather than about the
     * JSON — a long way from the cause.
     */
    private static Map<String, List<String>> fieldsOf(Map<String, Object> fields) {
        // A null body member and an empty one mean the same thing to the validator, which has a
        // clearer message for it than a NullPointerException here would.
        if (fields == null) {
            return Map.of();
        }
        Map<String, List<String>> normalised = new LinkedHashMap<>();
        fields.forEach((name, value) -> normalised.put(name, valuesOf(name, value)));
        return normalised;
    }

    private static List<String> valuesOf(String name, Object value) {
        if (value == null) {
            return List.of("");
        }
        if (value instanceof String s) {
            return List.of(s);
        }
        if (value instanceof List<?> list) {
            List<String> values = new ArrayList<>(list.size());
            for (Object element : list) {
                if (element != null && !(element instanceof String)) {
                    throw new IllegalArgumentException(
                            "field '" + name + "': every value must be a string, got "
                                    + element.getClass().getSimpleName());
                }
                values.add(element == null ? "" : (String) element);
            }
            return values;
        }
        throw new IllegalArgumentException(
                "field '" + name + "': value must be a string or an array of strings, got "
                        + value.getClass().getSimpleName());
    }

    /** Parses {@code DOMAIN/PROJECT}, defaulting to the credentialed project. */
    private AlmProjectRef resolve(String project) {
        if (project == null || project.isBlank()) {
            return AlmProjectRef.sandboxOf(credentials);
        }
        int slash = project.indexOf('/');
        if (slash <= 0 || slash == project.length() - 1) {
            throw new IllegalArgumentException("project must be 'DOMAIN/PROJECT'");
        }
        return new AlmProjectRef(project.substring(0, slash), project.substring(slash + 1));
    }

    // ---- errors -------------------------------------------------------------------------------

    /** Refused before anything left the BFF. Every problem, so a form is fixed in one pass. */
    @ExceptionHandler(AlmWriteValidator.RejectedException.class)
    public ResponseEntity<WriteDto.WriteResponse> invalid(AlmWriteValidator.RejectedException e) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(WriteDto.WriteResponse.rejectedByValidation(e.problems()));
    }

    /**
     * The record moved since the caller read it.
     *
     * <p>⚠️ A 409 here means the conflict was <em>detected</em>, not that concurrent writes are
     * prevented. ALM has no optimistic locking (probe 31) and a write landing between the check and
     * the request is still lost.
     *
     * <p>⚠️ The detail names the <em>field</em> that moved, which is the point of the check being
     * value-based: "someone else changed this record" was previously raised for a stamp that moved
     * because a child was filed underneath, with nothing on the record differing (probe 34).
     */
    @ExceptionHandler(AlmStaleWriteGuard.ConflictException.class)
    public ResponseEntity<Map<String, String>> conflict(AlmStaleWriteGuard.ConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "version-conflict", "detail", e.getMessage()));
    }

    /** The policy's message names a pseudonym, so a 403 cannot be used to enumerate the tenant. */
    @ExceptionHandler(AlmAccessPolicy.AccessDeniedException.class)
    public ResponseEntity<Map<String, String>> denied(AlmAccessPolicy.AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "access-denied", "detail", e.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, UnsupportedOperationException.class})
    public ResponseEntity<Map<String, String>> badRequest(RuntimeException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", "bad-request", "detail", e.getMessage()));
    }
}
