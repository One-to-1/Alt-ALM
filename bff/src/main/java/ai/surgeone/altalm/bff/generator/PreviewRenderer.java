package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.write.AlmEntityBody;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import ai.surgeone.altalm.bff.generator.plan.FieldValue;
import ai.surgeone.altalm.bff.generator.plan.GenNode;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;
import ai.surgeone.altalm.bff.generator.plan.RowProblem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Renders a {@link ResolvedRun} as the {@link DryRunPreview} an operator approves.
 *
 * <p><strong>Every row goes through {@link AlmWriteValidator#validate}</strong> — the same validator
 * every UI write passes — so a preview with no problems means the run's bodies pass every check
 * Alt-ALM applies anywhere. A reference to a row not yet created, and a tree root, are validated as
 * the placeholder {@code 1}: what matters to the validator is that the field exists and accepts a
 * record id, and {@code 1} is a well-formed one whichever of Number or Reference the project types
 * the field as.
 *
 * <p>Makes no ALM call of its own; the validator reads metadata the loader has just refreshed, which
 * the catalog then serves from cache.
 */
public final class PreviewRenderer {

    /** What a Ref or Root stands in as for validation. */
    static final String ID_PLACEHOLDER = "1";

    public DryRunPreview render(ResolvedRun run, ProjectContext context, AlmWriteValidator validator) {
        List<RowProblem> problems = new ArrayList<>(run.problems());
        Map<String, List<DryRunPreview.SampleField>> samples = new TreeMap<>();
        Map<Integer, List<String>> levels = new TreeMap<>();
        int requests = 0;
        boolean anyTyped = false;

        for (GenNode node : run.nodes()) {
            String collection = node.entity().collection();
            List<String> level = levels.computeIfAbsent(node.level(), l -> new ArrayList<>());
            if (!level.contains(collection)) {
                level.add(collection);
            }
            // Coverage always answers 5xx and commits on this deployment (probes 38, 39), so each
            // coverage row is a POST plus the verify read that settles it.
            requests += requestsFor(node);
            anyTyped |= node.fields().containsKey("type-id");

            List<String> order = wireOrder(node);
            if (!samples.containsKey(collection)) {
                List<DryRunPreview.SampleField> sample = new ArrayList<>();
                for (String field : order) {
                    sample.add(new DryRunPreview.SampleField(field,
                            node.fields().get(field).stream().map(v -> shown(v, context)).toList()));
                }
                samples.put(collection, sample);
            }

            Map<String, List<String>> body = new LinkedHashMap<>();
            for (String field : order) {
                body.put(field, node.fields().get(field).stream().map(PreviewRenderer::forValidation).toList());
            }
            // P6: a picture row is an upload plus a defect description PUT, not an attachment entity body - so what
            // is validated is the one field it writes, against the defect's metadata.
            String entity = node.entity() == GenEntity.MEMO_IMAGE ? GenEntity.DEFECT.entity() : node.entity().entity();
            if (node.entity() == GenEntity.MEMO_IMAGE) {
                body = Map.of("description", body.get("description"));
            }
            for (AlmWriteValidator.Problem p : validator.validate(context.project(), entity, body)) {
                problems.add(new RowProblem(node.key(), p.field(), p.code(), p.detail()));
            }
        }

        List<String> unverified = new ArrayList<>(run.unverified());
        if (anyTyped) {
            unverified.add("requirement bodies are validated against the per-subtype field set when ALM "
                    + "serves one, and silently against the entity-level set when it does not (probe 25 "
                    + "found the two differ little)");
        }

        return new DryRunPreview(run.runId(), Long.toString(run.seed()), run.digest(), run.dateAnchor(),
                run.counts(), List.copyOf(levels.values()), samples, problems, requests, unverified);
    }

    /**
     * The node's fields in the order the write will send them — asked of {@link AlmEntityBody}
     * itself rather than re-derived, so the preview cannot disagree with the wire.
     */
    static List<String> wireOrder(GenNode node) {
        AlmEntityBody body = AlmEntityBody.of(node.entity().entity());
        node.fields().forEach((field, values) -> body.setAll(field, values.stream().map(v -> "").toList()));
        return body.orderedFieldNames();
    }

    private static String shown(FieldValue v, ProjectContext context) {
        return switch (v) {
            case FieldValue.Literal l -> l.value();
            case FieldValue.Ref r -> "<" + r.nodeKey() + ">";
            case FieldValue.Root r -> "<root:" + context.rootId(r.collection()) + ">";
        };
    }

    private static String forValidation(FieldValue v) {
        return switch (v) {
            case FieldValue.Literal l -> l.value();
            case FieldValue.Ref r -> ID_PLACEHOLDER;
            case FieldValue.Root r -> ID_PLACEHOLDER;
        };
    }

    /**
     * Requests one row costs. Coverage: the POST plus the verify read that settles it. An instance: the test's
     * type is the plan's, so only the POST. A run (S2): the newest run read before and after the start, the
     * start itself, and the verdict unless it is the start's own {@code Not Completed}.
     */
    static int requestsFor(GenNode node) {
        return switch (node.entity()) {
            case REQ_COVERAGE -> 2;
            case RUN -> node.single("status") instanceof ai.surgeone.altalm.bff.generator.plan.FieldValue.Literal l
                    && GeneratorWriter.RUN_STARTED.equals(l.value()) ? 3 : 4;
            default -> 1;
        };
    }
}
