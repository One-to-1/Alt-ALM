package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.generator.plan.CanonicalJson;
import ai.surgeone.altalm.bff.generator.plan.RowProblem;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * What the operator sees before approving a run (data-generator-spec §3, "dry-run output"): exact
 * counts, the level structure, one fully rendered sample per collection, every problem, and the
 * digest that execution must match.
 *
 * @param runId             the run marker every name carries
 * @param seed              the seed, as a <strong>string</strong>: a 64-bit seed does not survive a
 *                          JavaScript number, and an echoed seed that rounds is a different run
 * @param digest            what {@code GeneratorGate.permit} compares at execute time
 * @param dateAnchor        the stamped "today", or null
 * @param counts            rows per collection
 * @param levels            execution levels, each the collections written at that level in order
 * @param samples           collection → the first planned row's body, in exactly the field order
 *                          {@code AlmEntityBody} will send it (probe 4: order is load-bearing). A
 *                          reference to another planned row shows as {@code <REQ-003>}, a tree root
 *                          as {@code <root:0>}
 * @param problems          plan-level problems first, then every row's validator problems, in row
 *                          order. Empty means nothing is <em>knowably</em> wrong — not that every
 *                          write will commit (the validator's own caveat)
 * @param estimatedRequests write requests the run will cost at minimum: one per named row and two per
 *                          coverage row, since coverage always answers 5xx and is verified by a read
 *                          (probes 38, 39). Any other 5xx adds a verify read; nothing here promises
 *                          a duration (spec §3: no per-write latency has been measured)
 * @param unverified        assumptions behind this run that no probe has confirmed
 */
public record DryRunPreview(String runId, String seed, String digest, LocalDate dateAnchor,
                            SortedMap<String, Integer> counts, List<List<String>> levels,
                            Map<String, List<SampleField>> samples, List<RowProblem> problems,
                            int estimatedRequests, List<String> unverified) {

    /** One field of a sample row. {@code values} is a list because ALM's model is (probe 33). */
    public record SampleField(String field, List<String> values) {
        public SampleField {
            values = List.copyOf(values);
        }
    }

    public DryRunPreview {
        counts = Collections.unmodifiableSortedMap(new TreeMap<>(counts));
        levels = levels.stream().map(List::copyOf).toList();
        samples = Collections.unmodifiableSortedMap(new TreeMap<>(samples));
        problems = List.copyOf(problems);
        unverified = List.copyOf(unverified);
    }

    /** The value model for {@link CanonicalJson#write} — what the golden file pins. */
    public Map<String, Object> toCanonical() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", runId);
        m.put("seed", seed);
        m.put("digest", digest);
        m.put("dateAnchor", dateAnchor);
        m.put("counts", new TreeMap<>(counts));
        m.put("levels", levels);
        Map<String, Object> s = new TreeMap<>();
        samples.forEach((collection, fields) -> {
            List<Object> out = new ArrayList<>();
            for (SampleField f : fields) {
                Map<String, Object> fm = new LinkedHashMap<>();
                fm.put("field", f.field());
                fm.put("values", f.values());
                out.add(fm);
            }
            s.put(collection, out);
        });
        m.put("samples", s);
        m.put("problems", CanonicalJson.problems(problems));
        m.put("estimatedRequests", estimatedRequests);
        m.put("unverified", unverified);
        return m;
    }
}
