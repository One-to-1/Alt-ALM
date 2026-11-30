package ai.surgeone.altalm.bff.generator.plan;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The one textual form of a plan: what is digested, and what the golden file holds.
 *
 * <p><strong>Why hand-rolled.</strong> A digest is only useful if the same run always produces the
 * same bytes — across machines, JDKs and library upgrades. A JSON library's pretty-printer is free
 * to change its whitespace between versions, and its map ordering depends on configuration someone
 * can change without thinking of the digest. This writer has a deliberately tiny value model and one
 * output form:
 * <ul>
 *   <li>Every JSON <strong>object</strong> has its keys sorted (by {@link String#compareTo}). JSON
 *       objects are unordered by definition, so anything whose order <em>means</em> something is
 *       written as an <strong>array</strong> instead — a node's fields, whose order is load-bearing
 *       on the wire (probe 4), are a list of {@code {"name", "values"}} pairs, never an object.</li>
 *   <li>Two-space indent, {@code \n} line ends, a trailing newline, and every character outside
 *       printable ASCII escaped as {@code \}{@code uXXXX} — so the bytes do not depend on a file
 *       encoding or a platform line separator.</li>
 *   <li>Values: null, String, Boolean, Integer, Long, {@link LocalDate} (ISO), List, Map.
 *       <strong>No floating point</strong>: a double's text form is a formatting decision this
 *       class does not want to own; anything fractional goes in as a string.</li>
 * </ul>
 */
public final class CanonicalJson {

    private CanonicalJson() {
    }

    /** The canonical text of a value built from the types listed on the class. */
    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        writeValue(out, value, 0);
        out.append('\n');
        return out.toString();
    }

    /** Lower-case hex SHA-256 of the canonical text's UTF-8 bytes. */
    public static String sha256(String canonical) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // Every Java platform is required to provide SHA-256.
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * The run's digest: SHA-256 over its nodes, the project context's fingerprint and the date
     * anchor. Exactly what changes the rows that would be written — and nothing else, so a digest
     * mismatch at execute time always means "this is not the run you approved".
     */
    public static String digest(List<GenNode> nodes, String contextFingerprint, LocalDate dateAnchor) {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("contextFingerprint", contextFingerprint);
        in.put("dateAnchor", dateAnchor);
        in.put("nodes", nodes(nodes));
        return sha256(write(in));
    }

    /** The value model of a run, for the golden file. */
    public static Map<String, Object> run(ResolvedRun run) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", run.runId());
        // A string: a 64-bit seed does not survive a JavaScript number, and the golden file is read
        // by the same eyes that read the preview.
        m.put("seed", Long.toString(run.seed()));
        m.put("dateAnchor", run.dateAnchor());
        m.put("digest", run.digest());
        m.put("counts", new TreeMap<>(run.counts()));
        m.put("nodes", nodes(run.nodes()));
        m.put("unverified", run.unverified());
        m.put("problems", problems(run.problems()));
        return m;
    }

    /** The value model of a node list. */
    public static List<Object> nodes(List<GenNode> nodes) {
        List<Object> out = new ArrayList<>(nodes.size());
        for (GenNode n : nodes) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", n.key());
            m.put("collection", n.entity().collection());
            m.put("level", n.level());
            List<Object> fields = new ArrayList<>();
            n.fields().forEach((name, values) -> {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("name", name);
                f.put("values", values.stream().map(CanonicalJson::fieldValue).toList());
                fields.add(f);
            });
            m.put("fields", fields);
            List<Object> identity = new ArrayList<>();
            n.identity().forEach((name, value) -> {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("name", name);
                f.put("value", fieldValue(value));
                identity.add(f);
            });
            m.put("identity", identity);
            m.put("dependsOn", n.dependsOn());
            out.add(m);
        }
        return out;
    }

    /** The value model of problems — a list, because their order is the order rows are written. */
    public static List<Object> problems(List<RowProblem> problems) {
        List<Object> out = new ArrayList<>();
        for (RowProblem p : problems) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("nodeKey", p.nodeKey());
            m.put("field", p.field());
            m.put("code", p.code());
            m.put("detail", p.detail());
            out.add(m);
        }
        return out;
    }

    /** A literal is its string; a reference and a root are tagged objects, so none can collide. */
    static Object fieldValue(FieldValue v) {
        return switch (v) {
            case FieldValue.Literal l -> l.value();
            case FieldValue.Ref r -> Map.of("ref", r.nodeKey());
            case FieldValue.Root r -> Map.of("root", r.collection());
        };
    }

    private static void writeValue(StringBuilder out, Object v, int depth) {
        switch (v) {
            case null -> out.append("null");
            case String s -> writeString(out, s);
            case Boolean b -> out.append(b);
            case Integer i -> out.append(i);
            case Long l -> out.append(l);
            case LocalDate d -> writeString(out, d.toString());
            case Map<?, ?> m -> writeObject(out, m, depth);
            case List<?> l -> writeArray(out, l, depth);
            default -> throw new IllegalArgumentException(
                    "not part of the canonical value model: " + v.getClass().getName());
        }
    }

    private static void writeObject(StringBuilder out, Map<?, ?> map, int depth) {
        if (map.isEmpty()) {
            out.append("{}");
            return;
        }
        TreeMap<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (!(e.getKey() instanceof String k)) {
                throw new IllegalArgumentException("object keys must be strings");
            }
            sorted.put(k, e.getValue());
        }
        out.append("{\n");
        int i = 0;
        for (Map.Entry<String, Object> e : sorted.entrySet()) {
            indent(out, depth + 1);
            writeString(out, e.getKey());
            out.append(": ");
            writeValue(out, e.getValue(), depth + 1);
            out.append(++i < sorted.size() ? ",\n" : "\n");
        }
        indent(out, depth);
        out.append('}');
    }

    private static void writeArray(StringBuilder out, List<?> list, int depth) {
        if (list.isEmpty()) {
            out.append("[]");
            return;
        }
        out.append("[\n");
        for (int i = 0; i < list.size(); i++) {
            indent(out, depth + 1);
            writeValue(out, list.get(i), depth + 1);
            out.append(i + 1 < list.size() ? ",\n" : "\n");
        }
        indent(out, depth);
        out.append(']');
    }

    private static void writeString(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || c > 0x7E) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static void indent(StringBuilder out, int depth) {
        out.append("  ".repeat(depth));
    }
}
