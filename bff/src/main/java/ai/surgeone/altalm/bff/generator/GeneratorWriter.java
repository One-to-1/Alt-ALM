package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import ai.surgeone.altalm.bff.alm.read.AlmAttachmentClient;
import ai.surgeone.altalm.bff.api.AttachmentService;
import ai.surgeone.altalm.bff.api.LinkService;
import ai.surgeone.altalm.bff.api.InstanceService;
import ai.surgeone.altalm.bff.api.RecordService;
import ai.surgeone.altalm.bff.api.RunService;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.api.WriteDto;
import ai.surgeone.altalm.bff.generator.plan.ProvenanceNames;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The generator's only door to ALM's write path — and the only generator class allowed to hold a
 * write-capable service ({@code GeneratorIsGatedTest}).
 *
 * <p>Every method takes a {@link WritePermit}, which only {@link GeneratorGate#permit} can mint, so a
 * write that skipped the gate does not compile. Each call also re-checks the gate
 * ({@link GeneratorGate#requireExecutable}) — a permit outlives the moment it was minted, and the
 * check is free.
 *
 * <p><strong>It never throws for a write it attempted.</strong> Every outcome is a {@link RowOutcome}
 * the executor can record and act on, because an exception escaping after a POST is exactly how a
 * write that committed gets read as "failed, retry". The mapping is deliberately lopsided:
 * <ul>
 *   <li>{@link RowOutcome.Kind#NOT_SENT} for exactly the three exception types known to fire before
 *       any I/O — the write validator's refusal, the access policy's, and the generator gate's;</li>
 *   <li>{@link RowOutcome.Kind#MAY_HAVE_COMMITTED} for <em>any other</em> exception. Some of those
 *       (an {@code IllegalArgumentException} from a collection check) also fire before I/O, but
 *       telling them apart by type would be a guess, and a wrong NOT_SENT is a duplicate row on
 *       resume while a wrong MAY_HAVE_COMMITTED costs one find.</li>
 * </ul>
 *
 * <p>Nothing here retries. A row that is not settled halts the run; resume finds before it re-sends.
 *
 * <p>⚠️ Details never carry an upstream exception's message: it may hold the request URL, and so the
 * real domain and project. ALM's own refusal text is kept (the operator needs "The field 'X' is
 * required"), with the domain and project masked to the pseudonym in case it ever echoes them.
 */
@Component
public class GeneratorWriter {

    private final GeneratorGate gate;
    private final RecordService records;
    private final LinkService links;
    private final InstanceService instances;
    private final RunService runs;
    private final AttachmentService attachments;
    private final AlmAttachmentClient attachmentReads;

    @org.springframework.beans.factory.annotation.Autowired
    public GeneratorWriter(GeneratorGate gate, RecordService records, LinkService links, InstanceService instances,
                           RunService runs, AttachmentService attachments, AlmAttachmentClient attachmentReads) {
        this.gate = gate;
        this.records = records;
        this.links = links;
        this.instances = instances;
        this.runs = runs;
        this.attachments = attachments;
        this.attachmentReads = attachmentReads;
    }

    /** P4b S2 wiring: runs, no attached pictures. */
    public GeneratorWriter(GeneratorGate gate, RecordService records, LinkService links, InstanceService instances,
                           RunService runs) {
        this(gate, records, links, instances, runs, null, null);
    }

    /** P4b S1 wiring: instances, no runs. */
    public GeneratorWriter(GeneratorGate gate, RecordService records, LinkService links, InstanceService instances) {
        this(gate, records, links, instances, null);
    }

    /** Pre-P4b wiring, for tests that write no Test Lab rows. */
    public GeneratorWriter(GeneratorGate gate, RecordService records, LinkService links) {
        this(gate, records, links, null, null);
    }

    /** The status a started run already has, so a plan whose verdict it is needs no second write. */
    public static final String RUN_STARTED = "Not Completed";

    /**
     * P4b S2: starts one run on a generated instance and gives it its verdict - two writes, through
     * {@link RunService} like Test Lab's "Start run" (probe 49): a {@code Not Completed} status on the INSTANCE,
     * which makes ALM create the run, then the verdict on the RUN, which creates nothing.
     *
     * <p>⚠️ Never a verdict written to the instance: every instance status write creates another run.
     *
     * <p>A run that started but whose verdict did not store comes back unsettled WITH the run's id, so the
     * run halts; resume finds the run by its instance and sends the verdict again ({@link #runVerdict}), which
     * is safe because a run's status write is idempotent.
     */
    public RowOutcome startRun(WritePermit permit, String instanceId, String verdict) {
        Objects.requireNonNull(permit, "permit");
        try {
            if (runs == null) {
                // Inside the try, like createInstance: the Intent line is written, so this must settle.
                throw new IllegalStateException("this writer was built without run support");
            }
            gate.requireExecutable(permit);
            // Two reads around the write: the newest run before and after (RunService#start).
            RowOutcome started = plusRequests(classify(runs.start(permit.project(), instanceId), permit.project()), 2);
            if (!started.settled()) {
                return started;
            }
            RowOutcome v = runVerdict(permit, started.id(), verdict);
            return new RowOutcome(v.settled() ? started.kind() : v.kind(), started.id(), started.outcome(),
                    started.verified(), started.retried(), v.settled() ? started.errorId() : v.errorId(),
                    v.settled() ? started.detail()
                            : "the run started (" + started.id() + ") but its verdict was not stored: " + v.detail(),
                    started.requests() + v.requests());
        } catch (RuntimeException e) {
            return fromException(e, permit.project());
        }
    }

    /**
     * P6: files a defect's generated picture as an ATTACHMENT and points its description at it - two writes, like
     * {@link #startRun}: the upload ({@link AttachmentService#uploadMemoImage}, rich content, verified on a 5xx by
     * size), then the description with {@link ai.surgeone.altalm.bff.generator.plan.HtmlText#IMAGE_SLOT} replaced
     * by the absolute address of the name ALM STORED (probe 40 renames a duplicate; probe 37 resolves by name).
     *
     * <p>A picture filed whose description did not store comes back unsettled WITH the attachment's id; resume finds
     * it by its file name and sends the description again ({@link #memoImageDescription}), an idempotent PUT.
     */
    public RowOutcome attachMemoImage(WritePermit permit, String defectId, String fileName, long seed,
                                      String description) {
        Objects.requireNonNull(permit, "permit");
        try {
            if (attachments == null || attachmentReads == null) {
                throw new IllegalStateException("this writer was built without attachment support");
            }
            gate.requireExecutable(permit);
            WriteDto.WriteResponse up = attachments.uploadMemoImage(permit.project(), GenEntity.DEFECT.collection(),
                    defectId, fileName, ai.surgeone.altalm.bff.generator.plan.InlineImage.png(seed));
            // The upload lists the attachments before and verifies after a 5xx: two reads around the write.
            RowOutcome filed = plusRequests(classify(up, permit.project()), 1);
            if (!filed.settled()) {
                return filed;
            }
            RowOutcome d = memoImageDescription(permit, defectId, filed.id(), description);
            return new RowOutcome(d.settled() ? filed.kind() : d.kind(), filed.id(), filed.outcome(),
                    filed.verified(), filed.retried(), d.settled() ? filed.errorId() : d.errorId(),
                    d.settled() ? filed.detail()
                            : "the picture was filed (" + filed.id() + ") but the description was not stored: "
                                    + d.detail(),
                    filed.requests() + d.requests());
        } catch (RuntimeException e) {
            return fromException(e, permit.project());
        }
    }

    /** Puts a defect's description back with its filed picture's address in the slot. Idempotent. */
    public RowOutcome memoImageDescription(WritePermit permit, String defectId, String attachmentId,
                                           String description) {
        Objects.requireNonNull(permit, "permit");
        try {
            gate.requireExecutable(permit);
            String stored = attachmentReads.list(permit.project(), GenEntity.DEFECT.collection(), defectId).stream()
                    .filter(a -> a.id().equals(attachmentId)).map(AlmAttachmentClient.AlmAttachment::name)
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("picture " + attachmentId
                            + " is not listed on defect " + defectId));
            String src = attachmentReads.memoSrc(permit.project(), GenEntity.DEFECT.collection(), defectId, stored);
            String html = description.replace(ai.surgeone.altalm.bff.generator.plan.HtmlText.IMAGE_SLOT,
                    src.replace("&", "&amp;").replace("\"", "&quot;"));
            WriteDto.WriteResponse w = records.update(permit.project(), GenEntity.DEFECT.collection(), defectId,
                    Map.of("description", List.of(html)), Map.of());
            boolean took = w != null && ("COMMITTED".equals(w.outcome())
                    || ("UNKNOWN".equals(w.outcome()) && w.verified()));
            RowOutcome c = classify(w, permit.project());
            return took
                    ? new RowOutcome(RowOutcome.Kind.COMMITTED, attachmentId, w.outcome(), w.verified(), w.retried(),
                            "", "picture filed and shown in the description", c.requests() + 1)
                    : plusRequests(c, 1);
        } catch (RuntimeException e) {
            return fromException(e, permit.project());
        }
    }

    /**
     * Writes a started run's verdict - idempotent, so resume re-sends it to a run it recovered. A verdict of
     * {@value #RUN_STARTED} is what the start already wrote, and costs nothing.
     */
    public RowOutcome runVerdict(WritePermit permit, String runId, String verdict) {
        Objects.requireNonNull(permit, "permit");
        if (RUN_STARTED.equals(verdict)) {
            return new RowOutcome(RowOutcome.Kind.COMMITTED, runId, "COMMITTED", false, false, "",
                    "started; the verdict is the start's own status", 0);
        }
        try {
            gate.requireExecutable(permit);
            WriteDto.WriteResponse w = records.update(permit.project(), GenEntity.RUN.collection(), runId,
                    Map.of("status", List.of(verdict)), Map.of());
            // An update answers with the record's id or none; the run's id is already known either way.
            boolean took = w != null && ("COMMITTED".equals(w.outcome())
                    || ("UNKNOWN".equals(w.outcome()) && w.verified()));
            RowOutcome c = classify(w, permit.project());
            return took
                    ? new RowOutcome(RowOutcome.Kind.COMMITTED, runId, w.outcome(), w.verified(), w.retried(),
                            w.errorId(), c.detail(), c.requests())
                    : new RowOutcome(c.kind() == RowOutcome.Kind.COMMITTED ? RowOutcome.Kind.UNRESOLVED_UNKNOWN
                            : c.kind(), runId, c.outcome(), c.verified(), c.retried(), c.errorId(), c.detail(),
                            c.requests());
        } catch (RuntimeException e) {
            return fromException(e, permit.project());
        }
    }

    private static RowOutcome plusRequests(RowOutcome r, int extra) {
        return new RowOutcome(r.kind(), r.id(), r.outcome(), r.verified(), r.retried(), r.errorId(), r.detail(),
                r.requests() + extra);
    }

    /**
     * P4b: adds one generated test to one generated test set, through {@link InstanceService} — the same path,
     * subtype derivation and verification as the Execution Grid's "Add tests".
     */
    public RowOutcome createInstance(WritePermit permit, String testSetId, String testId, String testType) {
        Objects.requireNonNull(permit, "permit");
        try {
            if (instances == null) {
                // Inside the try: the executor has already written the row's Intent line, so this must
                // settle as an outcome - a throw would leave the manifest with no Settled or Halted line.
                throw new IllegalStateException("this writer was built without Test Lab support");
            }
            gate.requireExecutable(permit);
            return classify(instances.add(permit.project(), testSetId, testId, testType), permit.project());
        } catch (RuntimeException e) {
            return fromException(e, permit.project());
        }
    }

    /**
     * Creates one named row.
     *
     * @param entity   a <em>named</em> {@link GenEntity}; link rows go through {@link #link}
     * @param fields   the body, ids already substituted. Its {@code name} must carry this run's
     *                 provenance prefix
     * @param identity the fields that find this row again — {@code name} + {@code parent-id}
     * @throws IllegalStateException before any call, for a caller's bug: a nameless entity, an empty
     *                               identity, or a name without the run prefix
     */
    public RowOutcome create(WritePermit permit, GenEntity entity, Map<String, List<String>> fields,
                             Map<String, String> identity) {
        Objects.requireNonNull(permit, "permit");
        Objects.requireNonNull(entity, "entity");
        if (!entity.named()) {
            throw new IllegalStateException(entity + " is not a named row; write it through "
                    + (entity.link() ? "link(), whose shape comes from relation metadata" : "createValue()"));
        }
        if (identity == null || identity.isEmpty()) {
            throw new IllegalStateException("a generator row needs an identity — without one a 5xx "
                    + "cannot be verified and resume cannot find the row");
        }
        requireProvenance(permit, fields);
        try {
            gate.requireExecutable(permit);
            WriteDto.WriteResponse response = records.create(permit.project(), entity.collection(),
                    fields, identity);
            return classify(response, permit.project());
        } catch (RuntimeException e) {
            return fromException(e, permit.project());
        }
    }

    /**
     * Creates one nameless <em>value</em> row — a step-parameter (probe 44: the canonical field order
     * commits against a token-free Route-A parameter). It has no name to carry the provenance prefix,
     * so its provenance is transitive: the resolver only ever points it at a design step and a
     * test-parameter of the same run, and cleanup re-checks both ends before deleting one.
     *
     * @param identity the fields that find the row again: {@code parent-id}, {@code used-by-owner-id}
     *                 and {@code used-by-owner-type}. ⚠️ ALM stores a duplicate of this tuple (probe
     *                 44), so uniqueness is the resolver's job and a find that sees two is AMBIGUOUS
     * @throws IllegalStateException before any call, for a caller's bug: an entity that is not a value
     *                               row, or an empty identity
     */
    public RowOutcome createValue(WritePermit permit, GenEntity entity, Map<String, List<String>> fields,
                                  Map<String, String> identity) {
        Objects.requireNonNull(permit, "permit");
        Objects.requireNonNull(entity, "entity");
        if (entity.kind() != GenEntity.Kind.VALUE) {
            throw new IllegalStateException(entity + " is not a value row");
        }
        if (identity == null || identity.isEmpty()) {
            throw new IllegalStateException("a generator row needs an identity — without one a 5xx "
                    + "cannot be verified and resume cannot find the row");
        }
        try {
            gate.requireExecutable(permit);
            WriteDto.WriteResponse response = records.create(permit.project(), entity.collection(),
                    fields, identity);
            return classify(response, permit.project());
        } catch (RuntimeException e) {
            return fromException(e, permit.project());
        }
    }

    /**
     * Creates one link row through a metadata-derived shape.
     *
     * @param shape  from {@code ProjectContext.linkShapes()}, never hand-built (ADR 0005)
     * @param owner  the entity the owner end belongs to — with {@code target}, decides whether equal
     *               ids could be one record (only when both are the same collection)
     * @throws IllegalStateException before any call, when the shape names a collection the generator
     *                               does not link into
     */
    public RowOutcome link(WritePermit permit, TabDto.Link shape, GenEntity owner, String ownerId,
                           GenEntity target, String targetId) {
        Objects.requireNonNull(permit, "permit");
        Objects.requireNonNull(shape, "shape");
        if (GenEntity.ofCollection(shape.collection()).filter(GenEntity::link).isEmpty()) {
            throw new IllegalStateException("'" + shape.collection()
                    + "' is not a link collection the generator writes");
        }
        try {
            gate.requireExecutable(permit);
            WriteDto.WriteResponse response = links.linkWith(permit.project(), shape, ownerId,
                    targetId, owner == target);
            return classify(response, permit.project());
        } catch (RuntimeException e) {
            return fromException(e, permit.project());
        }
    }

    /**
     * Finds the row an earlier attempt may have created — resume's find-before-create. A read, but
     * it still takes the permit: it is only ever asked on the way to a write.
     *
     * @return {@link Lookup.State#FOUND} with the id, ABSENT, AMBIGUOUS (two or more matches — sending
     *         again would make another), or FAILED (the question could not be asked or answered)
     */
    public Lookup find(WritePermit permit, GenEntity entity, Map<String, String> identity) {
        Objects.requireNonNull(permit, "permit");
        Objects.requireNonNull(entity, "entity");
        if (identity == null || identity.isEmpty()) {
            throw new IllegalStateException("cannot find a row without an identity");
        }
        try {
            gate.requirePlannable(permit.project());
            // A run has no record-API identity (runs are not a writable collection): it is found by its
            // instance, and the generator starts at most one run per instance (the gate).
            List<String> ids = entity == GenEntity.RUN
                    ? requireRuns().runsOf(permit.project(), identity.get("testcycl-id"))
                    : entity == GenEntity.MEMO_IMAGE
                    ? memoImagesOf(permit, identity.get("defect-id"), identity.get("name"))
                    : records.findByIdentity(permit.project(), entity.collection(), identity);
            if (ids.isEmpty()) {
                return new Lookup(Lookup.State.ABSENT, null, "");
            }
            if (ids.size() > 1) {
                return new Lookup(Lookup.State.AMBIGUOUS, null, ids.size() + "+ rows match this identity");
            }
            String id = ids.getFirst();
            if (id == null || id.isBlank()) {
                return new Lookup(Lookup.State.FAILED, null, "a matching row came back without an id");
            }
            return new Lookup(Lookup.State.FOUND, id, "");
        } catch (GeneratorRefusedException e) {
            return new Lookup(Lookup.State.FAILED, null, e.refusal().code() + ": " + e.refusal().detail());
        } catch (RuntimeException e) {
            return new Lookup(Lookup.State.FAILED, null, describe(e));
        }
    }

    /**
     * A defect's attachments filed under this picture's name - or under ALM's rename of it ({@code x.png} ->
     * {@code x1.png}, probe 40). The name carries the run's provenance, so nothing else can match.
     */
    private List<String> memoImagesOf(WritePermit permit, String defectId, String fileName) {
        if (attachmentReads == null) {
            throw new IllegalStateException("this writer was built without attachment support");
        }
        String stem = fileName.endsWith(".png") ? fileName.substring(0, fileName.length() - 4) : fileName;
        java.util.regex.Pattern renamed = java.util.regex.Pattern.compile(
                java.util.regex.Pattern.quote(stem) + "[0-9]*\\.png");
        return attachmentReads.list(permit.project(), GenEntity.DEFECT.collection(), defectId).stream()
                .filter(a -> renamed.matcher(a.name()).matches())
                .map(AlmAttachmentClient.AlmAttachment::id).toList();
    }

    /**
     * Deletes one row a cleanup has ticketed (P4a S4). The ticket can only be made in
     * {@code generator.cleanup}, from a preview of rows that carry this run's provenance, so there is
     * no bare-delete path (AC6).
     *
     * <p>{@link RecordService#delete} already resolves a 5xx by checking absence, so an UNKNOWN that
     * comes back verified is a deletion. Anything else that is not COMMITTED is asked once more —
     * "is the row still there?" — because a cascade may have got there first (a test's delete takes
     * its coverage with it), and a row that is gone is the outcome the cleanup wanted however it got
     * there. Only a row <em>still present</em>, or a question that could not be answered, is a failure.
     *
     * @return {@link DeleteOutcome}; never throws for a delete it attempted
     */
    public DeleteOutcome delete(WritePermit permit, ai.surgeone.altalm.bff.generator.cleanup.DeletionTicket ticket) {
        Objects.requireNonNull(permit, "permit");
        Objects.requireNonNull(ticket, "ticket");
        if (GenEntity.ofCollection(ticket.collection()).isEmpty()) {
            throw new IllegalStateException("'" + ticket.collection() + "' is not a collection the generator writes");
        }
        String errorId = "";
        String detail = "";
        try {
            gate.requireExecutable(permit);
            WriteDto.WriteResponse r = records.delete(permit.project(), ticket.collection(), ticket.id());
            String outcome = r == null || r.outcome() == null ? "" : r.outcome();
            if ("COMMITTED".equals(outcome) || ("UNKNOWN".equals(outcome) && r.verified())) {
                return new DeleteOutcome(DeleteOutcome.State.DELETED, "");
            }
            errorId = r == null ? "altalm.no-response" : r.errorId();
            detail = r == null ? "the write path returned nothing" : mask(r.detail(), permit.project());
        } catch (GeneratorRefusedException e) {
            return new DeleteOutcome(DeleteOutcome.State.FAILED, e.refusal().code() + ": " + e.refusal().detail());
        } catch (AlmAccessPolicy.AccessDeniedException e) {
            return new DeleteOutcome(DeleteOutcome.State.FAILED,
                    "the access policy refused a delete in " + permit.project().pseudonym());
        } catch (RuntimeException e) {
            detail = describe(e);
        }
        return switch (exists(permit, ticket.collection(), ticket.id())) {
            case ABSENT -> new DeleteOutcome(DeleteOutcome.State.ALREADY_ABSENT, "");
            case PRESENT -> new DeleteOutcome(DeleteOutcome.State.FAILED,
                    "the row is still there" + (errorId == null || errorId.isBlank() ? "" : " (" + errorId + ")")
                            + (detail.isBlank() ? "" : ": " + detail));
            case UNKNOWN -> new DeleteOutcome(DeleteOutcome.State.FAILED,
                    "the delete did not report success and the row's presence could not be checked"
                            + (detail.isBlank() ? "" : ": " + detail));
        };
    }

    /**
     * Whether one row is still there — a read by id, asked only on the way to (or after) a delete,
     * so it takes the permit.
     */
    public Presence exists(WritePermit permit, String collection, String id) {
        Objects.requireNonNull(permit, "permit");
        try {
            gate.requirePlannable(permit.project());
            return records.findByIdentity(permit.project(), collection, Map.of("id", id)).isEmpty()
                    ? Presence.ABSENT
                    : Presence.PRESENT;
        } catch (RuntimeException e) {
            return Presence.UNKNOWN;
        }
    }

    /** The answer to {@link #exists}: "could not ask" is never "absent". */
    public enum Presence { PRESENT, ABSENT, UNKNOWN }

    /**
     * What became of one ticketed delete.
     *
     * @param detail why, for FAILED; pseudonymous
     */
    public record DeleteOutcome(State state, String detail) {
        public enum State { DELETED, ALREADY_ABSENT, FAILED }

        public DeleteOutcome {
            Objects.requireNonNull(state, "state");
            detail = detail == null ? "" : detail;
        }
    }

    /**
     * The answer to a find.
     *
     * @param id     the row's id, only for {@link State#FOUND}
     * @param detail why, for anything but FOUND/ABSENT; pseudonymous
     */
    private RunService requireRuns() {
        if (runs == null) {
            throw new IllegalStateException("this writer was built without run support");
        }
        return runs;
    }

    public record Lookup(State state, String id, String detail) {
        public enum State { FOUND, ABSENT, AMBIGUOUS, FAILED }

        public Lookup {
            Objects.requireNonNull(state, "state");
            detail = detail == null ? "" : detail;
        }
    }

    // ==========================================================================================

    /**
     * A named row's {@code name} must start with {@code <prefix>-<runId>-}: the provenance marker is
     * what cleanup and every human search key on (spec §2.4), and a row without it is
     * indistinguishable from a real one. Checked here as well as by construction in the resolver.
     */
    private void requireProvenance(WritePermit permit, Map<String, List<String>> fields) {
        String runPrefix = ProvenanceNames.runPrefix(gate.properties().getPrefix(), permit.runId()) + "-";
        List<String> names = fields == null ? null : fields.get("name");
        if (names == null || names.size() != 1 || names.getFirst() == null
                || !names.getFirst().startsWith(runPrefix)) {
            throw new IllegalStateException("a generated row's name must start with this run's prefix");
        }
    }

    private static RowOutcome classify(WriteDto.WriteResponse r, AlmProjectRef project) {
        if (r == null) {
            // A null response cannot have come from a write that never happened.
            return new RowOutcome(RowOutcome.Kind.MAY_HAVE_COMMITTED, null, null, false, false,
                    "altalm.no-response", "the write path returned nothing", 1);
        }
        String outcome = r.outcome() == null ? "" : r.outcome();
        boolean hasId = r.id() != null && !r.id().isBlank();
        int requests = 1 + (r.retried() ? 1 : 0) + ("UNKNOWN".equals(outcome) ? 1 : 0);
        String detail = mask(r.detail(), project);
        RowOutcome.Kind kind = switch (outcome) {
            case "COMMITTED" -> hasId ? RowOutcome.Kind.COMMITTED : RowOutcome.Kind.UNRESOLVED_UNKNOWN;
            case "UNKNOWN" -> r.verified() && hasId
                    ? RowOutcome.Kind.VERIFIED_UNKNOWN
                    : RowOutcome.Kind.UNRESOLVED_UNKNOWN;
            case "REJECTED" -> RowOutcome.Kind.REJECTED;
            // Validation refused the body before it left the BFF.
            case "INVALID" -> RowOutcome.Kind.NOT_SENT;
            default -> RowOutcome.Kind.MAY_HAVE_COMMITTED;
        };
        if ("COMMITTED".equals(outcome) && !hasId) {
            detail = "ALM reported the write committed but returned no id, so no child can point at it";
        }
        if (kind == RowOutcome.Kind.NOT_SENT) {
            requests = 0;
        }
        return new RowOutcome(kind, hasId ? r.id() : null, outcome, r.verified(), r.retried(),
                r.errorId(), detail, requests);
    }

    private static RowOutcome fromException(RuntimeException e, AlmProjectRef project) {
        if (e instanceof GeneratorRefusedException g) {
            return RowOutcome.notSent("altalm.generator-refused",
                    g.refusal().code() + ": " + g.refusal().detail());
        }
        if (e instanceof AlmWriteValidator.RejectedException v) {
            String fields = v.problems().stream().map(p -> p.field() + " " + p.code()).toList().toString();
            return RowOutcome.notSent("altalm.validation", "the validator refused the body: " + fields);
        }
        if (e instanceof AlmAccessPolicy.AccessDeniedException) {
            return RowOutcome.notSent("altalm.access-denied",
                    "the access policy refused a write to " + project.pseudonym());
        }
        return new RowOutcome(RowOutcome.Kind.MAY_HAVE_COMMITTED, null, null, false, false,
                "altalm.exception", describe(e) + " — the write may have been sent", 1);
    }

    /**
     * An exception named by type only. Its message is not used: it may carry the request URL and so
     * the real domain and project.
     */
    private static String describe(RuntimeException e) {
        if (e instanceof AlmReadRetry.ReadFailedException r) {
            return "a read failed (HTTP " + r.status() + ")";
        }
        return e.getClass().getSimpleName();
    }

    /** ALM text with the domain and project replaced by the pseudonym, and capped in length. */
    static String mask(String text, AlmProjectRef project) {
        if (text == null) {
            return "";
        }
        String out = text;
        for (String secret : new String[] {project.project(), project.domain()}) {
            // Under three characters a case-insensitive replace would shred ordinary words while
            // hiding next to nothing.
            if (secret != null && secret.strip().length() >= 3) {
                out = Pattern.compile(Pattern.quote(secret), Pattern.CASE_INSENSITIVE)
                        .matcher(out).replaceAll(Matcher.quoteReplacement(project.pseudonym()));
            }
        }
        out = out.replaceAll("[\\r\\n\\t]+", " ").strip();
        return out.length() > 300 ? out.substring(0, 300) + "…" : out;
    }
}
