package ai.surgeone.altalm.bff.alm.metadata;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Parses {@code customization/entities/{entity}/types}.
 *
 * <p>No HTTP dependency, like its siblings, so the parse is testable against the captured fixture.
 *
 * <p>⚠️ The payload nests {@code {"types":[...]}} — or {@code {"types":{"type":[...]}}} for some
 * entities (test, probe 42) — and each entry carries a {@code Fields} member
 * that is <strong>null</strong> on this endpoint — the per-type field set comes from
 * {@code types/{id}/fields} instead. Reading it here would produce an empty field list that looks
 * like "this subtype has no fields".
 */
public final class AlmEntityTypeParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AlmEntityTypeParser() {
    }

    /**
     * @return subtypes in server order; <strong>empty is a normal answer</strong> — most entities
     *         have none
     */
    public static List<AlmEntityType> parse(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        JsonNode types = MAPPER.readTree(json).path("types");
        // ⚠️ Two shapes for one endpoint (probe 42, 2026-11-30): requirement answers
        // {"types":[...]}, test answers {"types":{"type":[...]}}. Reading only the first made all 18
        // test subtypes parse as "none" — and that empty list was then written down as a fact about
        // ALM ("test has no subtypes") rather than about this parser.
        if (types.isObject() && types.path("type").isArray()) {
            types = types.path("type");
        }
        if (!types.isArray()) {
            return List.of();
        }
        List<AlmEntityType> out = new ArrayList<>(types.size());
        for (JsonNode t : types) {
            String id = t.path("id").asString("");
            // An entry with no id cannot be stored in a type-id field, so offering it would produce
            // a choice that fails on save.
            if (!id.isBlank()) {
                JsonNode risk = t.path("risk-analysis-type");
                out.add(new AlmEntityType(id, t.path("name").asString(""),
                        yesNo(t.path("has-direct-coverage")),
                        risk.isString() || risk.isNumber() ? risk.asString("") : ""));
            }
        }
        return List.copyOf(out);
    }

    /**
     * ALM's {@code "Y"}/{@code "N"} flag, as it appears on this endpoint.
     *
     * <p>The key is kebab-case {@code has-direct-coverage} with a string value, read from the
     * captured fixture ({@code tests/fixtures/customization-requirement-types.txt}) rather than
     * assumed — the same payload carries the PascalCase {@code Fields} beside it, so casing cannot
     * be guessed from a neighbour. There is no Boolean type in ALM's model (Y/N is a convention),
     * hence the string comparison.
     *
     * <p>Anything other than a clean Y or N — absent, null, a number, a lower-case variant this
     * fixture never showed — is {@link Optional#empty()}, not a guess in either direction.
     */
    private static Optional<Boolean> yesNo(JsonNode node) {
        if (node == null || !node.isString()) {
            return Optional.empty();
        }
        return switch (node.asString()) {
            case "Y" -> Optional.of(Boolean.TRUE);
            case "N" -> Optional.of(Boolean.FALSE);
            default -> Optional.empty();
        };
    }
}
