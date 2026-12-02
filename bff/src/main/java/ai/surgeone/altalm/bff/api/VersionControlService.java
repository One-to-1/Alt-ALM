package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient.VcOperation;
import ai.surgeone.altalm.bff.alm.write.AlmWriteResult;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Optional;
import java.util.Set;

/**
 * Check-out, check-in and undo-check-out for version-controlled records (P6, #177), over the documented REST
 * operations (OpenText REST reference: check-out, check-in, undo-check-out; "Version Control and Locking
 * Resources"). Versioning applies to requirements and tests (resources too, which Alt-ALM does not browse).
 *
 * <p>The reference recommends: "Use check-out and check-in if versioning is enabled" before updating. A PUT is not
 * documented as refused without one; the SPA follows the recommendation and offers Edit on a version-controlled
 * record only while it is checked out.
 *
 * <p>Every Alt-ALM user is ALM's one API user (ADR 0004 Add. 2, R22), so ALM records every check-out as that user,
 * and any office user can check in or undo a check-out another started.
 *
 * <p>A 5xx is UNKNOWN like every write, resolved by re-reading {@code vc-status}: a check-out landed if the record
 * now reads {@code Checked_Out}; a check-in or an undo landed if it reads {@code Checked_In}.
 */
@Service
public class VersionControlService {

    static final Set<String> VERSIONED = Set.of("requirements", "tests");
    static final String CHECKED_OUT = "Checked_Out";
    static final String CHECKED_IN = "Checked_In";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AlmWriteClient writes;
    private final AlmEntityClient reads;
    private final AlmAccessPolicy policy;

    public VersionControlService(AlmWriteClient writes, AlmEntityClient reads, AlmAccessPolicy policy) {
        this.writes = writes;
        this.reads = reads;
        this.policy = policy;
    }

    /** @param operation {@code check-out}, {@code check-in} or {@code undo-check-out} */
    public WriteDto.WriteResponse apply(AlmProjectRef project, String collection, String id, String operation,
                                        String comment) {
        policy.checkWrite(project);
        if (!VERSIONED.contains(collection)) {
            throw new IllegalArgumentException("version control applies to requirements and tests, not '"
                    + collection + "'");
        }
        if (id == null || !id.matches("\\d+")) {
            throw new IllegalArgumentException("a record id is required, got '" + id + "'");
        }
        VcOperation op = switch (operation == null ? "" : operation) {
            case "check-out" -> VcOperation.CHECK_OUT;
            case "check-in" -> VcOperation.CHECK_IN;
            case "undo-check-out" -> VcOperation.UNDO_CHECK_OUT;
            default -> throw new IllegalArgumentException("unknown version-control operation '" + operation + "'");
        };
        AlmWriteResult result = writes.versionControl(project, collection, id, op, body(op, comment));
        String expect = op == VcOperation.CHECK_OUT ? CHECKED_OUT : CHECKED_IN;
        if (result.needsVerification()) {
            result = writes.verify(result, () -> expect.equals(status(project, collection, id))
                    ? Optional.of(id) : Optional.empty());
        }
        String done = op == VcOperation.CHECK_OUT ? "checked out"
                : op == VcOperation.CHECK_IN ? "checked in" : "check-out undone";
        return WriteDto.WriteResponse.of(result, switch (result.outcome()) {
            case COMMITTED -> done;
            case REJECTED -> result.errorTitle().isBlank() ? "ALM refused the " + op.path() : result.errorTitle();
            case UNKNOWN -> result.verifiedId().isPresent()
                    ? "ALM returned a server error, but the record now reads " + done
                    : "ALM returned a server error and the record's version status is unknown. Reload it before "
                            + "trying again";
        });
    }

    /**
     * The operation's parameters as JSON, or null when there are none (then no body and no content type).
     *
     * <p>⚠️ FLAT, not wrapped. The reference's JSON sample wraps them - {@code {"CheckOutParameters":{"Comment":..}}}
     * - and this server refuses exactly that with a 500 {@code Unrecognized field "CheckOutParameters" (class
     * ...versioning.CheckOutParameters ... known properties: "Version", "Comment", "Ids")} - the body IS the
     * parameters object (live, 2026-12-02; the refused attempt changed nothing). A check-out with no body: 201.
     */
    static String body(VcOperation op, String comment) {
        String c = comment == null ? "" : comment.strip();
        return switch (op) {
            case CHECK_OUT -> {
                if (c.isEmpty()) {
                    yield null;
                }
                ObjectNode m = MAPPER.createObjectNode();
                m.put("Comment", c);
                yield MAPPER.writeValueAsString(m);
            }
            // OverrideLastVersion false: a check-in makes a NEW version, never rewrites the last one.
            case CHECK_IN -> {
                ObjectNode m = MAPPER.createObjectNode();
                if (!c.isEmpty()) {
                    m.put("Comment", c);
                }
                m.put("OverrideLastVersion", false);
                yield MAPPER.writeValueAsString(m);
            }
            case UNDO_CHECK_OUT -> null;
        };
    }

    private String status(AlmProjectRef project, String collection, String id) {
        return reads.page(project, collection, AlmQuery.none().filter("id", id).fields("id", "vc-status"))
                .entities().stream().findFirst().flatMap(e -> e.first("vc-status")).orElse("");
    }
}
