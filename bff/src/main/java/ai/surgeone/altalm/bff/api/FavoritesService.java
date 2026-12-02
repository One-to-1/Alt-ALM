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

    /** A favorite as the grid applies it: the same three things an Alt-ALM saved view holds. */
    public record Favorite(String id, String name, Map<String, String> filters, String sort, boolean desc,
                           List<String> columns) {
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
            for (JsonNode w : filter.path("Where").path("Field")) {
                String name = w.path("Name").asString("");
                if (!name.isBlank()) {
                    filters.put(name, w.path("Value").asString(""));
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
            out.add(new Favorite(f.path("id").asString(""), f.path("name").asString(""), filters, sort, desc, columns));
        }
        out.sort(Comparator.comparing(Favorite::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }
}
