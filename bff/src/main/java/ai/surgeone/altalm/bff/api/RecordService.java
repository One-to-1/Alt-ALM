package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.alm.write.AlmCommentWriter;
import ai.surgeone.altalm.bff.alm.write.AlmEntityBody;
import ai.surgeone.altalm.bff.alm.write.AlmStaleWriteGuard;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient;
import ai.surgeone.altalm.bff.alm.write.AlmWriteResult;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Record CRUD, and the place an {@code UNKNOWN} write stops being a shrug.
 *
 * <p>{@code AlmWriteClient} deliberately refuses to decide whether a 5xx committed the row: it does
 * not know what identifies the row a caller was trying to write, so it returns {@code UNKNOWN} and
 * offers {@code verify(result, finder)}. This class is where that finder gets written, because here
 * the identifying question is answerable — a create knows the name it sent, an update knows the
 * values it sent, and a delete knows the id.
 *
 * <p>⚠️ <strong>Verification is best-effort and says so.</strong> Names are not unique in ALM, so a
 * create whose name matches two rows resolves nothing and stays {@code UNKNOWN}. That is the honest
 * answer: picking the first match would invent a fact, and the caller's next step (refresh and look)
 * differs from "here is your row" in a way that matters.
 */
@Service
public class RecordService {

    /**
     * Collections this API will write. A subset of {@link AlmCollections}'s read allowlist, and
     * narrower for reasons rather than caution.
     *
     * <p>{@code attachments} is absent because an attachment is not a JSON entity: it is written
     * through its own multipart routes, by {@code AttachmentService}. {@code runs} is absent
     * because runs <strong>cannot be created directly</strong> — {@code POST runs} fails
     * definitively, and the only working route is a status {@code PUT} on a test-instance that makes
     * the server synthesize a {@code Fast_Run}. Offering either here would be an endpoint that
     * always fails.
     */
    private static final Set<String> WRITABLE_COLLECTIONS = Set.of(
            "requirements", "tests", "defects", "design-steps",
            "test-sets", "test-instances", "test-folders", "test-set-folders",
            "releases", "release-cycles", "release-folders",
            "defect-links", "req-traces", "requirement-coverages",
            // Created through ParameterService, which owns the body ALM needs; edited and deleted
            // here like any row with an id (probe 41).
            "test-parameters",
            // Write-only: no read surface (AlmCollections.writeOnlyEntityOf). Probes 43, 44.
            "milestones", "step-parameters",
            // Test Resources: a create needs two fields metadata does not offer - see createDefaults (probe 64).
            "resources");

    /**
     * Collections this API will UPDATE but never create or delete. A run is made by a status PUT on its test
     * instance ({@link RunService}) and its run-steps are copied from the design steps, so neither has a
     * create here; but once a run exists its verdict and its steps' results are ordinary field writes
     * (probe 49: {@code PUT runs/{id}} and {@code PUT run-steps/{id}} both store, read back). Deleting a run
     * is ALM's history, and is left to ALM.
     */
    private static final Set<String> UPDATE_ONLY_COLLECTIONS = Set.of("runs", "run-steps");

    private final AlmWriteClient writes;
    private final AlmEntityClient reads;
    private final AlmMetadataCatalog metadata;
    private final AlmWriteValidator validator;
    private final AlmCommentWriter comments;
    private final AlmAccessPolicy policy;

    public RecordService(AlmWriteClient writes, AlmEntityClient reads, AlmMetadataCatalog metadata,
                         AlmWriteValidator validator, AlmCommentWriter comments,
                         AlmAccessPolicy policy) {
        this.writes = writes;
        this.reads = reads;
        this.metadata = metadata;
        this.validator = validator;
        this.comments = comments;
        this.policy = policy;
    }

    /**
     * Asserts the write is permitted before anything else looks at the project.
     *
     * <p>⚠️ Not redundant with {@link AlmWriteClient}'s own check, which stays the real boundary and
     * runs immediately before the I/O. This one is about the <em>message</em>: validation reads
     * metadata, metadata is access-checked for READS, so without this a POST to a project nobody
     * enrolled was refused with "read denied" — an accurate 403 that names the wrong operation and
     * sends the operator looking at the wrong setting.
     */
    private void checkWritable(AlmProjectRef project) {
        policy.checkWrite(project);
    }

    // ==========================================================================================

    /**
     * Creates one record, identified for verification by the name it was given.
     *
     * <p>The identifying question for a create is "does a row with the name we sent exist now?",
     * which is only answerable when a name was sent and matches exactly one row.
     */
    public WriteDto.WriteResponse create(AlmProjectRef project, String collection,
                                         Map<String, List<String>> fields) {
        String name = firstOf(fields, "name");
        Map<String, String> identity = name == null || name.isBlank()
                ? Map.of()
                : Map.of("name", name);
        return create(project, collection, fields, identity);
    }

    /**
     * Creates one record, told how to recognise it afterwards.
     *
     * <p>⚠️ The overload exists because <strong>a nameless create is not an unverifiable one</strong>.
     * A link row carries no name, so the name rule leaves every {@code UNKNOWN} link create
     * unresolved and serves it as a 502 saying "we cannot tell" — for a row whose identity is
     * completely known: it is the one joining these two records. A caller that knows which fields
     * identify its write says so here and gets a real answer instead.
     *
     * @param identity fields whose combination selects exactly the row this create would produce.
     *                 Empty means "no verification is possible", which correctly leaves an
     *                 {@code UNKNOWN} write unresolved rather than claiming a check that never ran.
     *                 <p>⚠️ Matching <em>several</em> rows is treated as no answer, not as success.
     *                 If ALM permits a duplicate link, a second create finds two rows and the
     *                 outcome stays {@code UNKNOWN} — the honest result, since neither row can be
     *                 shown to be this write's
     */
    public WriteDto.WriteResponse create(AlmProjectRef project, String collection,
                                         Map<String, List<String>> fields,
                                         Map<String, String> identity) {
        checkWritable(project);
        String entity = writableEntityOf(collection);
        fields = createDefaults(project, collection, fields);
        validator.check(project, entity, fields);

        AlmWriteResult result = writes.create(project, collection, bodyOf(entity, fields));

        if (result.needsVerification() && identity != null && !identity.isEmpty()) {
            result = writes.verify(result, () -> singleIdWhere(project, collection, identity));
        }
        return WriteDto.WriteResponse.of(result, detailFor(result, "create"));
    }

    /**
     * Fields ALM requires on create that its metadata does not offer the form (probe 64), filled only when the caller
     * did not send them. A resource needs {@code location-type} - read-only in metadata, list "Resource Location":
     * Local / Reference - and {@code owner} ("Created by"), which must be a real user name: the API user, whom ALM
     * credits with the write anyway.
     */
    private Map<String, List<String>> createDefaults(AlmProjectRef project, String collection,
                                                     Map<String, List<String>> fields) {
        if (!"resources".equals(collection)) {
            return fields;
        }
        Map<String, List<String>> out = new LinkedHashMap<>(fields);
        if (blank(out.get("location-type"))) {
            out.put("location-type", List.of("Local"));
        }
        if (blank(out.get("owner"))) {
            out.put("owner", List.of(reads.apiUserName()));
        }
        return out;
    }

    private static boolean blank(List<String> values) {
        return values == null || values.isEmpty() || values.stream().allMatch(v -> v == null || v.isBlank());
    }

    /**
     * Updates one record.
     *
     * @param expectedValues the values the caller's view was built on, for the fields it is
     *                       changing. Empty accepts overwriting a concurrent edit. ⚠️ Narrowed here
     *                       to {@code fields}' own keys before the check: a caller may legitimately
     *                       send a baseline for everything it displayed, and guarding a field this
     *                       write does not touch is exactly the false conflict probe 34 found.
     *                       Detection, not locking — see {@link AlmStaleWriteGuard}
     */
    public WriteDto.WriteResponse update(AlmProjectRef project, String collection, String id,
                                         Map<String, List<String>> fields,
                                         Map<String, List<String>> expectedValues) {
        checkWritable(project);
        String entity = UPDATE_ONLY_COLLECTIONS.contains(collection)
                ? AlmCollections.entityOf(collection)
                : writableEntityOf(collection);
        validator.check(project, entity, fields);

        Map<String, List<String>> guarded = new LinkedHashMap<>();
        if (expectedValues != null) {
            expectedValues.forEach((name, values) -> {
                if (fields.containsKey(name)) {
                    guarded.put(name, values);
                }
            });
        }
        if (!guarded.isEmpty()) {
            AlmStaleWriteGuard.check(guarded, currentValuesOf(project, collection, id,
                    List.copyOf(guarded.keySet())));
        }

        AlmWriteResult result = writes.update(project, collection, id, bodyOf(entity, fields));

        if (result.needsVerification()) {
            result = writes.verify(result, () -> valuesLanded(project, collection, entity, id, fields)
                    ? Optional.of(id)
                    : Optional.empty());
        }
        return WriteDto.WriteResponse.of(result, detailFor(result, "update"));
    }

    /**
     * Deletes one record.
     *
     * <p>⚠️ Deleting a container is not deleting its contents. ALM does not cascade the way callers
     * assume — an OTA folder delete left the tests inside it orphaned (probe 8) — so a caller
     * removing a tree works bottom-up or leaves rows behind that nothing lists.
     */
    public WriteDto.WriteResponse delete(AlmProjectRef project, String collection, String id) {
        checkWritable(project);
        writableEntityOf(collection);
        AlmWriteResult result = writes.delete(project, collection, id);

        // The one verification that is unambiguous: a deleted row is one that is no longer there.
        if (result.needsVerification()) {
            result = writes.verify(result, () -> rowExists(project, collection, id)
                    ? Optional.empty()
                    : Optional.of(id));
        }
        return WriteDto.WriteResponse.of(result, detailFor(result, "delete"));
    }

    /**
     * Adds a comment without destroying the ones already there.
     *
     * <p>Delegates to {@link AlmCommentWriter} rather than composing the merge here, because the
     * merge is the entire safety property: a memo PUT replaces the field, so a comment written
     * through {@link #update} deletes the record's whole comment history and answers 200 (probe 30).
     */
    public WriteDto.WriteResponse comment(AlmProjectRef project, String collection, String id,
                                          String author, String comment,
                                          Optional<String> expectedThread) {
        checkWritable(project);
        String entity = writableEntityOf(collection);
        AlmWriteResult result = comments.addComment(project, collection, entity, id, author, comment,
                expectedThread);
        return WriteDto.WriteResponse.of(result, detailFor(result, "comment"));
    }

    /** The comment field for an entity, so the SPA knows whether to offer a comment box at all. */
    public Optional<String> commentField(AlmProjectRef project, String collection) {
        return comments.commentFieldOf(project, writableEntityOf(collection));
    }

    // ==========================================================================================

    private static AlmEntityBody bodyOf(String entity, Map<String, List<String>> fields) {
        AlmEntityBody body = AlmEntityBody.of(entity);
        // Insertion order is irrelevant — AlmEntityBody re-ranks into the canonical order. Passing
        // the map through unchanged keeps that the single place the rule lives.
        fields.forEach(body::setAll);
        return body;
    }

    /** A field's first value, or null when it has none. For the single-value questions below. */
    private static String firstOf(Map<String, List<String>> fields, String name) {
        List<String> values = fields.get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    /**
     * Rejects a collection this API will not write, naming it as a decision rather than a 404.
     *
     * @throws IllegalArgumentException for a collection that is readable but not writable, which is
     *                                  a different answer from one that does not exist
     */
    private static String writableEntityOf(String collection) {
        if (!AlmCollections.isKnown(collection)) {
            java.util.Optional<String> writeOnly = AlmCollections.writeOnlyEntityOf(collection);
            if (writeOnly.isPresent() && WRITABLE_COLLECTIONS.contains(collection)) {
                return writeOnly.get();
            }
            throw new IllegalArgumentException("unknown collection '" + collection + "'");
        }
        if (!WRITABLE_COLLECTIONS.contains(collection)) {
            throw new IllegalArgumentException(
                    "'" + collection + "' is readable but not writable through this API — "
                            + "attachments have their own upload route and runs cannot be created "
                            + "directly (a status PUT on a test-instance makes ALM synthesize one)");
        }
        return AlmCollections.entityOf(collection);
    }

    /**
     * What the record holds right now, for the fields a write is about to replace.
     *
     * <p>⚠️ A row that is gone is an {@code IllegalArgumentException}, not an empty map. Reading a
     * deletion as "every field is empty" would let a guarded write sail through against a record
     * that no longer exists, and ALM's answer to that write is a 500 the caller cannot interpret.
     */
    /**
     * One field of one row, as ALM holds it now. For a caller in this package that must check a fact
     * about a row before writing it — {@link ParameterService} uses it to refuse editing a parameter
     * through a test it does not belong to.
     *
     * @throws IllegalArgumentException when the row does not exist
     */
    List<String> currentValue(AlmProjectRef project, String collection, String id, String field) {
        return currentValuesOf(project, collection, id, List.of(field)).get(field);
    }

    private Map<String, List<String>> currentValuesOf(AlmProjectRef project, String collection,
                                                      String id, List<String> fields) {
        List<String> requested = new ArrayList<>();
        requested.add("id");
        fields.forEach(f -> {
            if (!requested.contains(f)) {
                requested.add(f);
            }
        });
        AlmEntityPage.AlmEntity found = row(project, collection, id, requested)
                .orElseThrow(() -> new IllegalArgumentException(
                        "no " + collection + " row with id " + id + " — it may have been deleted"));
        Map<String, List<String>> values = new LinkedHashMap<>();
        fields.forEach(f -> values.put(f, found.all(f)));
        return values;
    }

    private boolean rowExists(AlmProjectRef project, String collection, String id) {
        return row(project, collection, id, List.of("id")).isPresent();
    }

    /**
     * Whether the values we sent are what the record now holds.
     *
     * <p>⚠️ Memo fields are excluded from the comparison, and their exclusion is not laziness: ALM
     * re-serialises a memo on the way in — wrapping a fragment in {@code <html><body>},
     * canonicalising {@code <br>} to {@code <br />} and applying whatever output sanitisation the
     * project is configured for (probe 27). A byte comparison would report a perfectly successful
     * write as unverified, every time.
     *
     * @return false when nothing comparable was sent, which correctly leaves the write UNKNOWN
     *         rather than claiming a verification that never happened
     */
    private boolean valuesLanded(AlmProjectRef project, String collection, String entity, String id,
                                 Map<String, List<String>> sent) {
        Map<String, FieldDescriptor> known = new LinkedHashMap<>();
        metadata.fields(project, entity).forEach(f -> known.put(f.name(), f));

        List<String> comparable = sent.keySet().stream()
                .filter(name -> {
                    FieldDescriptor d = known.get(name);
                    return d != null && d.type() != AlmFieldType.MEMO;
                })
                .toList();
        if (comparable.isEmpty()) {
            return false;
        }

        Optional<AlmEntityPage.AlmEntity> found = row(project, collection, id, comparable);
        if (found.isEmpty()) {
            return false;
        }
        for (String name : comparable) {
            // ⚠️ Compares EVERY value, not just the first. A multi-value write that landed only its
            // first value would otherwise verify as successful — which is precisely the corrupted
            // outcome probe 33 was run to rule out, and the one worth catching if it ever appears.
            List<String> expected = (sent.get(name) == null ? List.<String>of() : sent.get(name))
                    .stream().map(v -> v == null ? "" : v.trim()).toList();
            List<String> actual = found.get().all(name).stream().map(String::trim).toList();
            if (!expected.equals(actual)) {
                return false;
            }
        }
        return true;
    }

    private Optional<AlmEntityPage.AlmEntity> row(AlmProjectRef project, String collection,
                                                  String id, List<String> fields) {
        AlmEntityPage page = reads.page(project, collection, AlmQuery.none()
                .filter("id", id)
                .fields(fields.toArray(String[]::new))
                .pageSize(1));
        return page.entities().isEmpty() ? Optional.empty() : Optional.of(page.entities().getFirst());
    }

    /**
     * The id of the one row matching every filter, or empty when zero or several match.
     *
     * <p>Several is deliberately empty rather than "the first": names are not unique, and a verify
     * that picks arbitrarily would attach a stranger's id to the caller's write. The same rule is
     * what makes a duplicate link report {@code UNKNOWN} instead of a confident id.
     */
    private Optional<String> singleIdWhere(AlmProjectRef project, String collection,
                                           Map<String, String> filters) {
        List<String> ids;
        try {
            ids = idsWhere(project, collection, filters);
        } catch (UnsupportedOperationException e) {
            // AlmQuery refuses values containing ALM's own grammar characters (; [ ] }) rather than
            // inventing an escaping scheme the server does not document. An unverifiable name is a
            // fine outcome here; a wrongly-escaped filter matching other rows is not.
            return Optional.empty();
        }
        return ids.size() == 1 && !ids.getFirst().isEmpty() ? Optional.of(ids.getFirst()) : Optional.empty();
    }

    /**
     * The ids of rows matching every filter — at most two, which is all any caller needs to tell
     * "none", "exactly this one" and "more than one" apart. A matching row that came back without
     * an id is listed as an empty string, so it still counts as a match.
     *
     * @throws UnsupportedOperationException when a value carries ALM's own grammar characters, so no
     *                                       honest query for it exists
     */
    private List<String> idsWhere(AlmProjectRef project, String collection, Map<String, String> filters) {
        AlmQuery query = AlmQuery.none();
        for (Map.Entry<String, String> filter : filters.entrySet()) {
            query = query.filter(filter.getKey(), filter.getValue());
        }
        List<String> fields = new ArrayList<>();
        fields.add("id");
        filters.keySet().forEach(f -> {
            if (!fields.contains(f)) {
                fields.add(f);
            }
        });
        AlmEntityPage page = reads.page(project, collection,
                query.fields(fields.toArray(String[]::new)).pageSize(2));
        List<String> ids = new ArrayList<>();
        page.entities().forEach(e -> ids.add(e.id().orElse("")));
        return List.copyOf(ids);
    }

    /**
     * Finds the row a create with this identity would have produced — the record generator's
     * find-before-create on resume (P4a S3).
     *
     * <p>Returns the matching ids, <strong>at most two</strong>: empty means no such row, one id is
     * the row, and two means the identity is ambiguous. ⚠️ The three must stay distinguishable, which
     * is why this is not {@link #singleIdWhere}: that method folds "several" into "none", which is
     * right for verification (it then stays UNKNOWN) and exactly wrong here, where "none" means
     * "send it again" — a resume that read two matches as zero would create a third.
     *
     * <p>For the same reason a value no honest query can express is an exception, not an empty
     * result: "could not ask" is not "absent".
     *
     * <p>⚠️ Probe 42: ALM name filters are <strong>case-insensitive</strong>, so a name identity
     * matches regardless of case. The generator's names are upper-case and unique per run, so that
     * is harmless for them; a caller with mixed-case names that differ only in case would see two.
     *
     * @param identity field → exact value; every entry must match. Must not be empty
     * @throws IllegalArgumentException      for an empty identity or a collection this API does not
     *                                       write
     * @throws UnsupportedOperationException for a value carrying ALM's query grammar characters
     */
    public List<String> findByIdentity(AlmProjectRef project, String collection,
                                       Map<String, String> identity) {
        policy.checkRead(project);
        writableEntityOf(collection);
        if (identity == null || identity.isEmpty()) {
            throw new IllegalArgumentException("an identity is required — an empty one matches every row");
        }
        return idsWhere(project, collection, identity);
    }

    /** Says what the caller should do, in the one case where that is genuinely not obvious. */
    private static String detailFor(AlmWriteResult result, String operation) {
        return switch (result.outcome()) {
            case COMMITTED -> result.retried()
                    ? "committed on the second attempt — this project's metadata does not report a "
                            + "field the server requires (probe 9)"
                    : "committed";
            case REJECTED -> result.errorTitle().isBlank()
                    ? "ALM refused the " + operation
                    : result.errorTitle();
            case UNKNOWN -> result.verifiedId().isPresent()
                    ? "ALM returned a server error, but a follow-up query found the record — the "
                            + operation + " appears to have taken effect. Do not retry it"
                    : "ALM returned a server error and the outcome is genuinely unknown: the "
                            + operation + " may still have taken effect. Re-read the record before "
                            + "retrying — retrying blind is how duplicates get made";
        };
    }
}
