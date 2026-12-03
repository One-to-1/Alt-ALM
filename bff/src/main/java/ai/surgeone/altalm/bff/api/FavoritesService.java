package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient;
import ai.surgeone.altalm.bff.alm.write.AlmWriteResult;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * ALM's own favorites - its saved grid views - for one module, READ-ONLY (P6, #117/#160).
 *
 * <p>Only PUBLIC favorites: a private one is somebody's own view, and the API key (an admin) may see more than
 * that person meant to share.
 *
 * <p><strong>Saving</strong> (probe 57) writes a PUBLIC favorite into the module's root Public folder, as the JSON
 * mirror of the read shape. Every Alt-ALM user is ALM's one API user (ADR 0004 Add. 2), so a private favorite would
 * be private to everybody at once; public is the only honest choice. Verified for requirements (module 3) and
 * defects (module 0) only - which module number the other grids are is UNVERIFIED, so they are refused.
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

    /** What the grid asks to save: its view as it stands. */
    public record SaveRequest(String name, Map<String, String> filters, String sort, boolean desc,
                              List<String> columns) {
    }

    /** ALM's module number per entity, as favorites and their folders carry it - only those read off live data. */
    static final Map<String, String> MODULE_OF = Map.of("requirement", "3", "defect", "0");
    static final int COLUMN_WIDTH = 120;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AlmEntityClient entities;
    private final AlmWriteClient writes;
    private final AlmAccessPolicy policy;

    public FavoritesService(AlmEntityClient entities, AlmWriteClient writes, AlmAccessPolicy policy) {
        this.entities = entities;
        this.writes = writes;
        this.policy = policy;
    }

    /**
     * Saves the grid's view as a new PUBLIC ALM favorite (P6, #117/#160, probe 57). A 5xx is verified by finding a
     * favorite of that name that was not there before.
     */
    public WriteDto.WriteResponse save(AlmProjectRef project, String collection, SaveRequest request) {
        policy.checkWrite(project);
        if (!AlmCollections.isModule(collection)) {
            throw new IllegalArgumentException("favorites are kept for a module, not for '" + collection + "'");
        }
        String entity = AlmCollections.entityOf(collection);
        String module = MODULE_OF.get(entity);
        if (module == null) {
            throw new IllegalArgumentException("saving an ALM favorite is verified for requirements and defects only;"
                    + " which ALM module '" + collection + "' is has not been checked");
        }
        String name = request == null || request.name() == null ? "" : request.name().strip();
        if (name.isEmpty() || name.length() > 255) {
            throw new IllegalArgumentException("a favorite needs a name of 1 to 255 characters");
        }
        String body = body(entity, module, "0", name, request); // validates the filters before any ALM read
        String parent = publicFolder(project, module);
        body = body(entity, module, parent, name, request);
        Set<String> before = ids(entities.favoritesJson(project));
        AlmWriteResult result = writes.createFavorite(project, body);
        if (result.needsVerification()) {
            result = writes.verify(result, () -> findNew(project, name, before));
        }
        return WriteDto.WriteResponse.of(result, switch (result.outcome()) {
            case COMMITTED -> "saved as a public ALM favorite";
            case REJECTED -> result.errorTitle().isBlank() ? "ALM refused the favorite" : result.errorTitle();
            case UNKNOWN -> result.verifiedId().isPresent()
                    ? "ALM returned a server error, but the favorite now exists"
                    : "ALM returned a server error and whether the favorite was saved is unknown. Reload the "
                            + "favorites before saving again";
        });
    }

    /**
     * The favorite as ALM takes it (probe 57): the read shape, in the order the probe sent it. Filter values are
     * stored as LITERALS in ALM's grammar ({@link AlmQuery#literal}) - a favorite's value is an expression to its
     * readers, so {@code Not Completed} unquoted would mean "not Completed" in ALM's own client.
     */
    static String body(String entity, String module, String parent, String name, SaveRequest request) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("module-id", Integer.parseInt(module));
        root.put("parent-id", Integer.parseInt(parent));
        root.put("name", name);
        root.put("is-public", true);
        ObjectNode filter = root.putObject("Filter");
        ArrayNode where = filter.putObject("Where").putArray("Field");
        Map<String, String> filters = request.filters() == null ? Map.of() : request.filters();
        filters.forEach((field, value) -> {
            if (field.contains(".")) {
                throw new IllegalArgumentException("a filter by a related record ('" + field
                        + "') cannot be saved as an ALM favorite");
            }
            try {
                where.addObject().put("Name", field).put("Value", AlmQuery.literal(field, value));
            } catch (UnsupportedOperationException e) {
                throw new IllegalArgumentException("the filter on '" + field + "' holds a character a favorite "
                        + "cannot store safely");
            }
        });
        ArrayNode sort = filter.putObject("Sort").putArray("Field");
        if (request.sort() != null && !request.sort().isBlank()) {
            // ALM's tokens are Ascending/Descending; "DESC" is a 500 NPE (probe 57).
            sort.addObject().put("Name", request.sort())
                    .put("Direction", request.desc() ? "Descending" : "Ascending").put("Order", 1);
        }
        filter.putObject("Grouping").putArray("Field");
        filter.put("KeepHierarchical", false);
        filter.put("KeepDescendants", false);
        filter.put("Entity", entity);
        ObjectNode layout = root.putObject("Layout");
        layout.put("ViewLogicalName", "GRID");
        ArrayNode columns = layout.putArray("columns");
        for (String c : request.columns() == null ? List.<String>of() : request.columns()) {
            columns.addObject().put("Name", c).put("Width", COLUMN_WIDTH).put("Entity", entity);
        }
        return MAPPER.writeValueAsString(root);
    }

    /**
     * The module's root PUBLIC favorites folder for the desktop client - where ALM's own client files a public
     * favorite. Roots come in Private/Public pairs per module, beside a public "My Workspaces" root (probe 57), so the
     * one named {@code Public} is preferred, and anything but exactly one candidate is refused rather than guessed.
     */
    private String publicFolder(AlmProjectRef project, String module) {
        List<AlmEntityPage.AlmEntity> roots = entities.pageAll(project, "favorite-folders",
                        AlmQuery.none().filter("module-id", module)
                                .fields("id", "name", "parent-id", "module-id", "is-public", "web-client"), 2000)
                .stream()
                .filter(f -> f.first("parent-id").orElse("").equals("-1")
                        && f.first("module-id").orElse("").equals(module)
                        && f.first("is-public").orElse("").equals("Y")
                        && f.first("web-client").orElse("").equals("N"))
                .toList();
        List<AlmEntityPage.AlmEntity> named = roots.stream()
                .filter(f -> f.first("name").orElse("").equals("Public")).toList();
        List<AlmEntityPage.AlmEntity> pick = named.size() == 1 ? named : roots;
        if (pick.size() != 1) {
            throw new IllegalStateException("this project has no single public favorites folder for the module ("
                    + roots.size() + " candidates), so Alt-ALM will not guess where to save");
        }
        return pick.getFirst().first("id").orElseThrow();
    }

    private Optional<String> findNew(AlmProjectRef project, String name, Set<String> before) {
        JsonNode root = MAPPER.readTree(orEmpty(entities.favoritesJson(project)));
        for (JsonNode f : root.path("Favorites")) {
            String id = f.path("id").asString("");
            if (!before.contains(id) && name.equals(f.path("name").asString(""))) {
                return Optional.of(id);
            }
        }
        return Optional.empty();
    }

    private static Set<String> ids(String json) {
        JsonNode root = MAPPER.readTree(orEmpty(json));
        Set<String> out = new java.util.HashSet<>();
        root.path("Favorites").forEach(f -> out.add(f.path("id").asString("")));
        return out;
    }

    private static String orEmpty(String json) {
        return json == null || json.isBlank() ? "{}" : json;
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
