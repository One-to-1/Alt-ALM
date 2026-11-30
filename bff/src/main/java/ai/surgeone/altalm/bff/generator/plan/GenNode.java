package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.generator.GenEntity;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.SequencedMap;

/**
 * One row the run will create.
 *
 * @param key       stable within the run, e.g. {@code REQ-003} — what a {@link FieldValue.Ref}
 *                  names, and what the preview shows as {@code <REQ-003>}
 * @param entity    which allowlisted collection it goes into
 * @param level     its execution level: every node it depends on has a strictly lower level
 * @param fields    the body, in the order {@code AlmEntityBody} will serialise it. ⚠️ Order is
 *                  load-bearing on the wire (probe 4: a requirement commits only as
 *                  {@code name, parent-id, type-id}), so this is a {@link SequencedMap}, never a
 *                  hash map — and the canonical form renders it as an array, not an object
 * @param identity  the fields that find this row again after a 5xx, or on resume. Named rows:
 *                  {@code name} + {@code parent-id}. Link rows: both endpoints plus the shape's
 *                  fixed clauses. ⚠️ Probe 42: name filters are <strong>case-insensitive</strong>,
 *                  so a finder over this identity matches regardless of case — which is safe only
 *                  because generated names are unique ignoring case
 * @param dependsOn keys of the nodes that must be settled first; each appears earlier in the run
 */
public record GenNode(String key, GenEntity entity, int level,
                      SequencedMap<String, List<FieldValue>> fields,
                      SequencedMap<String, FieldValue> identity,
                      List<String> dependsOn) {

    public GenNode {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(entity, "entity");
        fields = freeze(fields);
        identity = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(identity));
        dependsOn = List.copyOf(dependsOn);
    }

    private static SequencedMap<String, List<FieldValue>> freeze(SequencedMap<String, List<FieldValue>> in) {
        LinkedHashMap<String, List<FieldValue>> copy = new LinkedHashMap<>();
        in.forEach((k, v) -> copy.put(k, List.copyOf(v)));
        return Collections.unmodifiableSequencedMap(copy);
    }

    /** The single value of a single-value field, or null when the field is absent. */
    public FieldValue single(String field) {
        List<FieldValue> v = fields.get(field);
        return v == null || v.isEmpty() ? null : v.getFirst();
    }
}
