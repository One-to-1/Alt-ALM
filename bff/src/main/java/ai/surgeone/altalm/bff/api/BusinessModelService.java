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
import java.util.List;

/**
 * ALM's Business Models module (probe 67). READ-ONLY.
 *
 * <p>REST has the folders ({@code bpm-folders}) and nothing else: the entity list names no model, element or path
 * resource (probe 65). OTA has all of it, so the models come through the sidecar - and an element carries the imported
 * diagram's geometry, which is what lets the SPA draw a model rather than only list it.
 */
@Service
public class BusinessModelService {

    /** The sidecar is absent, or not answering: the module cannot be read, and says which. */
    public static final class Unavailable extends RuntimeException {
        Unavailable(String reason) {
            super(reason);
        }
    }

    public record Folder(String id, String name, String parentId) {
    }

    public record Model(String id, String name, String parentId, String notation, String notationVersion,
                        String author, String status, String priority, Integer activities, Integer paths,
                        boolean subModel, String sourceFile, String importDate, String vendor) {
    }

    public record Tree(List<Folder> folders, List<Model> models) {
    }

    /**
     * One diagram element. {@code type} is ALM's element type ({@code bpmn_activity_task}, {@code epc_event},
     * {@code bpmn_connector_sequenceflow}, ...). A node has {@code x/y/width/height}; a connector has {@code points}
     * and the GUIDs of its two ends. Either may be absent - only what ALM stored is drawn.
     */
    public record Element(String id, String guid, String name, String type, String subtype, Double x, Double y,
                          Double width, Double height, List<double[]> points, String source, String target,
                          String pool, String lane, String embeddedIn, String visible, String testable,
                          String status, String requirementId) {
    }

    public record Path(String id, String name, Integer activities, String status, String priority,
                       String requirementId) {
    }

    public record Detail(Model model, List<Element> elements, List<Path> paths) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AlmEntityClient entities;
    private final OtaSidecarClient ota;
    private final AlmAccessPolicy access;

    public BusinessModelService(AlmEntityClient entities, OtaSidecarClient ota, AlmAccessPolicy access) {
        this.entities = entities;
        this.ota = ota;
        this.access = access;
    }

    public Tree tree(AlmProjectRef project) {
        access.checkRead(project);
        List<Folder> folders = entities.pageAll(project, "bpm-folders",
                        AlmQuery.none().fields("id", "name", "parent-id"), 2000)
                .stream().map(f -> new Folder(v(f, "id"), v(f, "name"), v(f, "parent-id"))).toList();
        JsonNode body = call(ota.configured() ? ota.bpmModels(project) : null);
        List<Model> models = new ArrayList<>();
        body.path("models").forEach(m -> models.add(model(m)));
        return new Tree(folders, models);
    }

    public Detail model(AlmProjectRef project, String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,8}")) {
            throw new IllegalArgumentException("model id must be a positive number");
        }
        // The tree's REST read is access-checked by the read client; this goes only to the sidecar, so check here.
        access.checkRead(project);
        JsonNode body = call(ota.configured() ? ota.bpmModel(project, id) : null);
        List<Element> elements = new ArrayList<>();
        body.path("elements").forEach(e -> elements.add(new Element(s(e, "BPME_ID"), s(e, "BPME_GUID"),
                s(e, "BPME_NAME"), s(e, "BPME_ELEMENT_TYPE_ID"), s(e, "BPME_SUBTYPE_ID"), d(e, "BPME_LOCATION_X"),
                d(e, "BPME_LOCATION_Y"), d(e, "BPME_WIDTH"), d(e, "BPME_HEIGHT"), points(s(e, "BPME_POINTS")),
                s(e, "BPME_SOURCE_GUID"), s(e, "BPME_TARGET_GUID"), s(e, "BPME_POOL_GUID"), s(e, "BPME_LANE_GUID"),
                s(e, "BPME_EMBEDDED_IN_GUID"), s(e, "BPME_IS_VISIBLE"), s(e, "BPME_IS_TESTABLE"),
                s(e, "BPME_STATUS"), s(e, "BPME_REP_REQ_ID"))));
        List<Path> paths = new ArrayList<>();
        body.path("paths").forEach(p -> paths.add(new Path(s(p, "BPMP_ID"), s(p, "BPMP_NAME"),
                i(p, "BPMP_ACTIVITIES_COUNT"), s(p, "BPMP_STATUS"), s(p, "BPMP_PRIORITY"), s(p, "BPMP_REP_REQ_ID"))));
        return new Detail(model(body.path("model")), elements, paths);
    }

    private static JsonNode call(OtaSidecarClient.Outcome outcome) {
        if (outcome == null) {
            throw new Unavailable("ALM keeps business models where only its OTA client reaches them, and this server "
                    + "does not run the OTA sidecar.");
        }
        if (outcome.status() == 0) {
            throw new Unavailable("The OTA sidecar is not answering, so the business models cannot be read.");
        }
        if (!outcome.ok()) {
            throw new IllegalStateException("ALM could not read the business models over OTA (sidecar "
                    + outcome.status() + ").");
        }
        return MAPPER.readTree(outcome.body());
    }

    private static Model model(JsonNode m) {
        return new Model(s(m, "BPMM_ID"), s(m, "BPMM_NAME"), s(m, "BPMM_PARENT_ID"), s(m, "BPMM_NOTATION"),
                s(m, "BPMM_NOTATION_VERSION"), s(m, "BPMM_AUTHOR"), s(m, "BPMM_STATUS"), s(m, "BPMM_PRIORITY"),
                i(m, "BPMM_ACTIVITIES_COUNT"), i(m, "BPMM_PATHS_COUNT"), "Y".equalsIgnoreCase(s(m, "BPMM_IS_SUB_MODEL")),
                s(m, "BPMM_SOURCE_FILE_NAME"), s(m, "BPMM_IMPORT_DATE"), s(m, "BPMM_VENDOR"));
    }

    /** {@code "x,y_x,y_..."} (probe 67) as coordinate pairs; anything unreadable yields no points, not a guess. */
    static List<double[]> points(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<double[]> out = new ArrayList<>();
        for (String pair : raw.split("_")) {
            String[] xy = pair.split(",");
            if (xy.length != 2) {
                return List.of();
            }
            try {
                out.add(new double[] {Double.parseDouble(xy[0].strip()), Double.parseDouble(xy[1].strip())});
            } catch (NumberFormatException e) {
                return List.of();
            }
        }
        return out;
    }

    private static String s(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isNull() || v.isMissingNode() || v.asString("").isEmpty() ? null : v.asString();
    }

    private static Double d(JsonNode n, String field) {
        String v = s(n, field);
        try {
            return v == null ? null : Double.valueOf(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer i(JsonNode n, String field) {
        Double v = d(n, field);
        return v == null ? null : v.intValue();
    }

    private static String v(AlmEntityPage.AlmEntity e, String field) {
        return e.first(field).filter(x -> !x.isEmpty()).orElse(null);
    }
}
