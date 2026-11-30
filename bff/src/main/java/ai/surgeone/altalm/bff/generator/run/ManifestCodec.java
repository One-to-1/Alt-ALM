package ai.surgeone.altalm.bff.generator.run;

import ai.surgeone.altalm.bff.generator.RowOutcome;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@link ManifestLine} ↔ one line of JSON. Hand-mapped rather than annotation-driven so the on-disk
 * format is visible in one place and cannot drift with a record's accessor names.
 *
 * <p>The seed is written as a string: a 64-bit seed does not survive a JavaScript number, and the
 * SPA (S8) will read these files' contents through the API.
 */
final class ManifestCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ManifestCodec() {
    }

    static String write(ManifestLine line) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (line) {
            case ManifestLine.Header h -> {
                m.put("type", "header");
                m.put("v", h.version());
                m.put("runId", h.runId());
                m.put("seed", Long.toString(h.seed()));
                m.put("digest", h.digest());
                m.put("project", h.projectPseudonym());
                m.put("prefix", h.prefix());
                m.put("testFolders", h.counts().testFolders());
                m.put("testsPerFolder", h.counts().testsPerFolder());
                m.put("requirements", h.counts().requirements());
                m.put("coveragePerRequirement", h.density().coveragePerRequirement());
                m.put("testSubtypeId", h.testSubtypeId());
                m.put("dateAnchor", h.dateAnchor() == null ? null : h.dateAnchor().toString());
                m.put("totalRows", h.totalRows());
                m.put("startedAt", str(h.startedAt()));
            }
            case ManifestLine.Resumed r -> {
                m.put("type", "resumed");
                m.put("at", str(r.at()));
            }
            case ManifestLine.Intent i -> {
                m.put("type", "intent");
                m.put("seq", i.seq());
                m.put("key", i.key());
                m.put("collection", i.collection());
                m.put("at", str(i.at()));
            }
            case ManifestLine.Settled s -> {
                m.put("type", "settled");
                m.put("seq", s.seq());
                m.put("key", s.key());
                m.put("collection", s.collection());
                m.put("kind", s.kind().name());
                m.put("id", s.id());
                m.put("outcome", s.outcome());
                m.put("verified", s.verified());
                m.put("retried", s.retried());
                m.put("errorId", s.errorId());
                m.put("elapsedMs", s.elapsedMs());
                m.put("requests", s.requests());
                m.put("at", str(s.at()));
            }
            case ManifestLine.Halted h -> {
                m.put("type", "halted");
                m.put("key", h.key());
                m.put("kind", h.kind().name());
                m.put("errorId", h.errorId());
                m.put("detail", h.detail());
                m.put("at", str(h.at()));
            }
            case ManifestLine.Finished f -> {
                m.put("type", "finished");
                m.put("at", str(f.at()));
            }
            case ManifestLine.Deleted d -> {
                m.put("type", "deleted");
                m.put("collection", d.collection());
                m.put("id", d.id());
                m.put("result", d.result());
                m.put("at", str(d.at()));
            }
        }
        String json = MAPPER.writeValueAsString(m);
        if (json.indexOf('\n') >= 0 || json.indexOf('\r') >= 0) {
            // JSON escapes control characters inside strings, so this cannot happen — but the line
            // discipline is the whole recovery story, so it is checked rather than assumed.
            throw new IllegalStateException("a manifest line must not contain a raw line break");
        }
        return json;
    }

    /**
     * @throws IllegalArgumentException for anything that is not a well-formed line of a known type
     */
    static ManifestLine read(String json) {
        JsonNode n;
        try {
            n = MAPPER.readTree(json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not a JSON line", e);
        }
        if (n == null || !n.isObject()) {
            throw new IllegalArgumentException("not a JSON object");
        }
        String type = text(n, "type");
        if (type == null) {
            throw new IllegalArgumentException("a manifest line has no type");
        }
        return switch (type) {
            case "header" -> new ManifestLine.Header(
                    integer(n, "v"), text(n, "runId"), Long.parseLong(required(n, "seed")),
                    text(n, "digest"), text(n, "project"), text(n, "prefix"),
                    new GenerationPlan.Counts(integer(n, "testFolders"), integer(n, "testsPerFolder"),
                            integer(n, "requirements")),
                    new GenerationPlan.Density(number(n, "coveragePerRequirement")),
                    text(n, "testSubtypeId"),
                    text(n, "dateAnchor") == null ? null : LocalDate.parse(text(n, "dateAnchor")),
                    integer(n, "totalRows"), instant(n, "startedAt"));
            case "resumed" -> new ManifestLine.Resumed(instant(n, "at"));
            case "intent" -> new ManifestLine.Intent(integer(n, "seq"), text(n, "key"),
                    text(n, "collection"), instant(n, "at"));
            case "settled" -> new ManifestLine.Settled(integer(n, "seq"), text(n, "key"),
                    text(n, "collection"), RowOutcome.Kind.valueOf(required(n, "kind")), text(n, "id"),
                    text(n, "outcome"), bool(n, "verified"), bool(n, "retried"), text(n, "errorId"),
                    longValue(n, "elapsedMs"), integer(n, "requests"), instant(n, "at"));
            case "halted" -> new ManifestLine.Halted(text(n, "key"),
                    RowOutcome.Kind.valueOf(required(n, "kind")), text(n, "errorId"),
                    text(n, "detail"), instant(n, "at"));
            case "finished" -> new ManifestLine.Finished(instant(n, "at"));
            case "deleted" -> new ManifestLine.Deleted(required(n, "collection"), required(n, "id"),
                    required(n, "result"), instant(n, "at"));
            default -> throw new IllegalArgumentException("unknown manifest line type '" + type + "'");
        };
    }

    private static String str(Instant at) {
        return at == null ? null : at.toString();
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() || v.isMissingNode() ? null : v.asString();
    }

    private static String required(JsonNode n, String field) {
        String v = text(n, field);
        if (v == null) {
            throw new IllegalArgumentException("a manifest line lacks '" + field + "'");
        }
        return v;
    }

    private static int integer(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isNumber()) {
            throw new IllegalArgumentException("a manifest line lacks numeric '" + field + "'");
        }
        return v.asInt();
    }

    private static long longValue(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isNumber()) {
            throw new IllegalArgumentException("a manifest line lacks numeric '" + field + "'");
        }
        return v.asLong();
    }

    private static double number(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isNumber()) {
            throw new IllegalArgumentException("a manifest line lacks numeric '" + field + "'");
        }
        return v.asDouble();
    }

    private static boolean bool(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v != null && v.isBoolean() && v.asBoolean();
    }

    private static Instant instant(JsonNode n, String field) {
        String v = text(n, field);
        return v == null ? null : Instant.parse(v);
    }
}
