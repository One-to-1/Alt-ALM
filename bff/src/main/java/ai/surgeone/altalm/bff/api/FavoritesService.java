package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ALM's own favorites - its saved grid views - for one module, READ-ONLY (P6, #117/#160).
 *
 * <p>Only PUBLIC favorites: a private one is somebody's own view, and the API key (an admin) may see more than
 * that person meant to share. Writing favorites is not built - a favorite is versioned in ALM (it is in the
 * versioning list) and its write contract is unprobed.
 */
@Service
public class FavoritesService {

    /**
     * A favorite as the grid applies it: the same three things an Alt-ALM saved view holds, plus the filter fields
     * the grid cannot send faithfully ({@link #sendable}) - named so the UI can say they were skipped.
     */
    public record Favorite(String id, String name, Map<String, String> filters, String sort, boolean desc,
                           List<String> columns, List<String> unsentFilters) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AlmEntityClient entities;
    private final AlmAccessPolicy policy;

    public FavoritesService(AlmEntityClient entities, AlmAccessPolicy policy) {
        this.entities = entities;
        this.policy = policy;
    }

    public List<Favorite> favorites(AlmProjectRef project, String collection) {
        policy.checkRead(project);
        if (!AlmCollections.isModule(collection)) {
            throw new IllegalArgumentException("favorites are kept for a module, not for '" + collection + "'");
        }
        return parse(entities.favoritesJson(project), AlmCollections.entityOf(collection));
    }

    /**
     * Whether a favorite's filter value survives the grid's filter route unchanged in meaning. A favorite stores an
     * ALM filter EXPRESSION, while the grid sends each value as one LITERAL and quotes it when it holds whitespace
     * (probe 26). So only one bare token, or one literal already wrapped in {@code "..."} or {@code ^...^} with no
     * quote of its kind inside, is sent. Anything else - {@code A Or "B C"}, {@code Not Completed} - would reach
     * ALM re-quoted: a nested-quote 400 (seen live, 2026-12-03) or, worse, a 200 answering a different question.
     */
    static boolean sendable(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (char q : new char[] {'"', '^'}) {
            if (value.length() >= 2 && value.charAt(0) == q && value.charAt(value.length() - 1) == q) {
                return value.substring(1, value.length() - 1).indexOf(q) < 0;
            }
        }
        return value.chars().noneMatch(c -> Character.isWhitespace(c) || c == '"' || c == '^');
    }

    /** The public favorites whose filter is over {@code entity}, by name. */
    static List<Favorite> parse(String json, String entity) {
        JsonNode root = MAPPER.readTree(json == null || json.isBlank() ? "{}" : json);
        List<Favorite> out = new ArrayList<>();
        for (JsonNode f : root.path("Favorites")) {
            JsonNode filter = f.path("Filter");
            if (!entity.equals(filter.path("Entity").asString("")) || !f.path("is-public").asBoolean(false)) {
                continue;
            }
            Map<String, String> filters = new LinkedHashMap<>();
            List<String> unsent = new ArrayList<>();
            for (JsonNode w : filter.path("Where").path("Field")) {
                String name = w.path("Name").asString("");
                String value = w.path("Value").asString("");
                if (name.isBlank()) {
                    continue;
                }
                if (sendable(value)) {
                    filters.put(name, value);
                } else {
                    unsent.add(name);
                }
            }
            List<JsonNode> sorts = new ArrayList<>();
            filter.path("Sort").path("Field").forEach(sorts::add);
            sorts.sort(Comparator.comparingInt(s -> s.path("Order").asInt(0)));
            String sort = sorts.isEmpty() ? "" : sorts.getFirst().path("Name").asString("");
            boolean desc = !sorts.isEmpty() && sorts.getFirst().path("Direction").asString("").toUpperCase().startsWith("DESC");
            List<String> columns = new ArrayList<>();
            for (JsonNode c : f.path("Layout").path("columns")) {
                String name = c.path("Name").asString("");
                if (!name.isBlank() && entity.equals(c.path("Entity").asString(entity))) {
                    columns.add(name);
                }
            }
            out.add(new Favorite(f.path("id").asString(""), f.path("name").asString(""), filters, sort, desc, columns,
                    unsent));
        }
        out.sort(Comparator.comparing(Favorite::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }
}
