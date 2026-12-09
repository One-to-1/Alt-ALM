package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.ota.OtaSidecarClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ALM's Libraries module (P7d, probe 71). READ-ONLY.
 *
 * <p>REST has no library, library part or baseline resource at all; OTA has every one of them, so the whole module
 * comes through the sidecar. What the BFF adds is the part roots' <em>names</em>: a part stores only the root's table
 * and key, and for the tables REST can read, one {@code id[a OR b]} query per table turns those into names.
 *
 * <p>⚠️ A part's table is ALM's TABLE name ({@code REQ}, {@code ALL_LISTS}, ...), and probe 71 found that OTA also
 * accepts an entity name such as {@code TestFolder} - which posts fine and can then never be baselined. Such a part
 * is shown as it is, flagged, and never guessed into a folder.
 */
@Service
public class LibraryService {

    /** The sidecar is absent, or not answering: the module cannot be read, and says which. */
    public static final class Unavailable extends RuntimeException {
        Unavailable(String reason) {
            super(reason);
        }
    }

    public record Folder(String id, String name, String parentId) {
    }

    /**
     * One library part: a root ALM copies into each baseline. {@code collection} is the REST collection the root lives
     * in when Alt-ALM can read it, {@code rootName} its name when that read found it; {@code recognised} is false for a
     * table this build does not know (including probe 71's {@code TestFolder} shape).
     */
    public record Part(String id, String name, String table, String rootId, String kind, String collection,
                       String rootName, boolean recognised) {
    }

    /** {@code state}: {@code NOT_CAPTURED}, {@code CAPTURING}, {@code FAILED}, {@code CAPTURED}, or null if unknown. */
    public record Baseline(String id, String name, String state, boolean repositoryCaptured, String description,
                           String createdBy, String created) {
    }

    public record Library(String id, String name, String folderId, String description, String createdBy,
                          String created, List<Part> parts, List<Baseline> baselines) {
    }

    public record View(List<Folder> folders, List<Library> libraries) {
    }

    /** ALM's library-part tables (probe 71: {@code LibraryFactory.LibraryPartsEntitiesTables}). */
    private record Table(String kind, String collection) {
    }

    private static final Map<String, Table> TABLES = Map.of(
            "REQ", new Table("Requirements", "requirements"),
            "ALL_LISTS", new Table("Test Plan folder", "test-folders"),
            "RESOURCE_FOLDERS", new Table("Test Resources folder", "resource-folders"),
            // Business Components: REST answers 403 (probe 8), so no name lookup.
            "COMPONENT_FOLDER", new Table("Business Components folder", null));

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AlmEntityClient entities;
    private final OtaSidecarClient ota;
    private final AlmAccessPolicy access;

    public LibraryService(AlmEntityClient entities, OtaSidecarClient ota, AlmAccessPolicy access) {
        this.entities = entities;
        this.ota = ota;
        this.access = access;
    }

    public View view(AlmProjectRef project) {
        // The sidecar call is not access-checked by a read client, so check here, before anything leaves.
        access.checkRead(project);
        JsonNode body = call(ota.configured() ? ota.libraries(project) : null);

        List<Folder> folders = new ArrayList<>();
        body.path("folders").forEach(f -> folders.add(
                new Folder(s(f, "LIBFOL_ID"), s(f, "LIBFOL_NAME"), s(f, "LIBFOL_PARENT_ID"))));

        // Every part root this project's REST can name, grouped by collection: one query per collection.
        Map<String, Set<String>> wanted = new LinkedHashMap<>();
        body.path("libraries").forEach(l -> l.path("parts").forEach(p -> {
            Table t = TABLES.get(s(p, "LIBPRT_ROOT_ENTITY"));
            String key = s(p, "LIBPRT_ROOT_KEY");
            if (t != null && t.collection() != null && key != null && key.matches("[0-9]{1,9}")) {
                wanted.computeIfAbsent(t.collection(), c -> new LinkedHashSet<>()).add(key);
            }
        }));
        Map<String, String> names = names(project, wanted);

        List<Library> libraries = new ArrayList<>();
        body.path("libraries").forEach(l -> {
            List<Part> parts = new ArrayList<>();
            l.path("parts").forEach(p -> {
                String table = s(p, "LIBPRT_ROOT_ENTITY");
                String key = s(p, "LIBPRT_ROOT_KEY");
                Table t = table == null ? null : TABLES.get(table);
                parts.add(new Part(s(p, "LIBPRT_ID"), s(p, "LIBPRT_NAME"), table, key,
                        t == null ? null : t.kind(), t == null ? null : t.collection(),
                        t == null || t.collection() == null ? null : names.get(t.collection() + "/" + key),
                        t != null));
            });
            List<Baseline> baselines = new ArrayList<>();
            l.path("baselines").forEach(b -> baselines.add(new Baseline(s(b, "BL_ID"), s(b, "BL_NAME"),
                    state(s(b, "BL_CAPTURE_STATE")), "Y".equalsIgnoreCase(s(b, "BL_IS_REPOSITORY_CAPTURED")),
                    plain(s(b, "BL_DESCRIPTION")), s(b, "BL_CREATED_BY"), s(b, "BL_CREATION_DATE"))));
            libraries.add(new Library(s(l, "LIB_ID"), s(l, "LIB_NAME"), s(l, "LIB_PARENT_ID"),
                    plain(s(l, "LIB_DESCRIPTION")), s(l, "LIB_CREATED_BY"), s(l, "LIB_CREATION_DATE"), parts,
                    baselines));
        });
        return new View(folders, libraries);
    }

    /** {@code collection/id} to name. A lookup that fails leaves those names out; the libraries still show. */
    private Map<String, String> names(AlmProjectRef project, Map<String, Set<String>> wanted) {
        Map<String, String> out = new HashMap<>();
        wanted.forEach((collection, ids) -> {
            try {
                for (AlmEntityPage.AlmEntity e : entities.pageAll(project, collection,
                        AlmQuery.none().filterAnyOf("id", List.copyOf(ids)).fields("id", "name"), 2000)) {
                    String id = e.first("id").orElse(null);
                    String name = e.first("name").filter(n -> !n.isEmpty()).orElse(null);
                    if (id != null && name != null) {
                        out.put(collection + "/" + id, name);
                    }
                }
            } catch (RuntimeException ex) {
                // Access is already checked; anything else here only costs the names.
            }
        });
        return out;
    }

    /** OTA's {@code TDAPI_BASELINE_CAPTURING_STATE} (probe 71): 0 none, 1 in progress, 2 fail, 3 complete. */
    static String state(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.strip()) {
            case "0" -> "NOT_CAPTURED";
            case "1" -> "CAPTURING";
            case "2" -> "FAILED";
            case "3" -> "CAPTURED";
            default -> null;
        };
    }

    /**
     * A description is a memo, so it may be an HTML document; the panel shows it as text. Tags go, the common entities
     * are decoded, whitespace collapses - the browser escapes whatever is left when it renders the string.
     */
    static String plain(String memo) {
        if (memo == null) {
            return null;
        }
        String text = memo.replaceAll("(?is)<(script|style|head)[^>]*>.*?</\\1>", " ")
                .replaceAll("<[^>]*>", " ")
                .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&amp;", "&")
                .replaceAll("\\s+", " ").strip();
        return text.isEmpty() ? null : text;
    }

    private static JsonNode call(OtaSidecarClient.Outcome outcome) {
        if (outcome == null) {
            throw new Unavailable("ALM keeps libraries and baselines where only its OTA client reaches them, and this "
                    + "server does not run the Windows add-on.");
        }
        if (outcome.status() == 0) {
            throw new Unavailable("The Windows add-on is not answering, so the libraries cannot be read.");
        }
        if (!outcome.ok()) {
            throw new IllegalStateException("ALM could not read the libraries over OTA (add-on "
                    + outcome.status() + ").");
        }
        return MAPPER.readTree(outcome.body());
    }

    private static String s(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isNull() || v.isMissingNode() || v.asString("").isEmpty() ? null : v.asString();
    }
}
