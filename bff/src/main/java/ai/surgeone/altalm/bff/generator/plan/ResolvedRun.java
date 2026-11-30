package ai.surgeone.altalm.bff.generator.plan;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * A plan made concrete: every row the run would create, in an order it can be created in.
 *
 * <p>This, not the plan, is what the operator approves: its {@link #digest} is shown in the preview
 * and {@code GeneratorGate.permit} refuses to execute anything whose digest differs. Same plan, same
 * seed, same project context → byte-identical canonical form → same digest (DryRunGoldenTest).
 *
 * @param runId       the six-hex run marker in every name (never derived from the seed)
 * @param seed        the seed it was resolved with
 * @param dateAnchor  the plan's stamped "today", or null when unstamped. Part of the digest
 * @param digest      SHA-256 over the canonical form of {@link #nodes}, the context fingerprint and
 *                    the date anchor — see {@link CanonicalJson#digest}
 * @param nodes       topologically ordered: every {@code dependsOn} key appears earlier
 * @param counts      rows per collection, every S2 collection present even when zero
 * @param unverified  assumptions this run rests on that no probe has confirmed, for the preview
 * @param problems    plan-level problems the resolver found (an unknown subtype, say). Not part of
 *                    the digest: they are derived from the nodes and the context, which are
 */
public record ResolvedRun(String runId, long seed, LocalDate dateAnchor, String digest,
                          List<GenNode> nodes, SortedMap<String, Integer> counts,
                          List<String> unverified, List<RowProblem> problems) {

    public ResolvedRun {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(digest, "digest");
        nodes = List.copyOf(nodes);
        counts = Collections.unmodifiableSortedMap(new TreeMap<>(counts));
        unverified = List.copyOf(unverified);
        problems = List.copyOf(problems);
    }
}
