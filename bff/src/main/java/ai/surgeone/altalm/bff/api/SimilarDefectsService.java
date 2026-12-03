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
import java.util.List;
import java.util.Map;

/**
 * Feasibility #108: ALM's Find Similar Defects, which only OTA can answer (probe 59). The sidecar returns ids in
 * ALM's order and no score; this names them with one REST read. READ-ONLY end to end.
 */
@Service
public class SimilarDefectsService {

    /** More than a screen of matches is a sign the ratio is too low, not a list anyone reads. */
    static final int MAX_ITEMS = 50;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Item(String id, String name, String status, String severity) {
    }

    /** {@code total} counts every match; {@code items} holds the first {@link #MAX_ITEMS}, in ALM's order. */
    public record Result(int ratio, int total, List<Item> items) {
    }

    /** No sidecar, or it is not answering: 503. {@code code} is the error token the SPA keys on. */
    public static final class Unavailable extends RuntimeException {
        private final String code;

        Unavailable(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** OTA answered with an error: 502, carrying the sidecar's body (already masked there). */
    public static final class Failed extends RuntimeException {
        private final String body;

        Failed(String body) {
            super("OTA could not find similar defects");
            this.body = body;
        }

        public String body() {
            return body;
        }
    }

    private final OtaSidecarClient sidecar;
    private final AlmEntityClient entities;
    private final AlmAccessPolicy access;

    public SimilarDefectsService(OtaSidecarClient sidecar, AlmEntityClient entities, AlmAccessPolicy access) {
        this.sidecar = sidecar;
        this.entities = entities;
        this.access = access;
    }

    /** Exactly one of {@code id} and {@code text}; {@code ratio} 1-100, higher is stricter. */
    public Result find(AlmProjectRef project, String id, String text, int ratio) {
        if ((id == null) == (text == null) || ratio < 1 || ratio > 100
                || (id != null && !id.matches("[1-9][0-9]{0,8}")) || (text != null && text.isBlank())) {
            throw new IllegalArgumentException("give a defect id or a text, and a ratio from 1 to 100");
        }
        // Enrolment first: the sidecar holds the same key and would read any project it is asked about.
        access.checkRead(project);
        if (!sidecar.configured()) {
            throw new Unavailable("ota-sidecar-not-configured",
                    "Finding similar defects needs ALM's desktop API, and no OTA sidecar is configured here.");
        }
        OtaSidecarClient.Outcome outcome =
                sidecar.similarDefects(project, id, text == null ? null : text.strip(), ratio);
        if (outcome.status() == 0) {
            throw new Unavailable("ota-sidecar-unreachable", "The OTA sidecar is configured but not answering.");
        }
        if (!outcome.ok()) {
            throw new Failed(outcome.body());
        }
        JsonNode ids = MAPPER.readTree(outcome.body()).path("ids");
        List<String> all = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            all.add(ids.get(i).asString(""));
        }
        List<String> head = all.subList(0, Math.min(all.size(), MAX_ITEMS));
        return new Result(ratio, all.size(), named(project, head));
    }

    private List<Item> named(AlmProjectRef project, List<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, AlmEntityPage.AlmEntity> byId = new HashMap<>();
        AlmQuery query = AlmQuery.none().filterAnyOf("id", ids).fields("id", "name", "status", "severity")
                .pageSize(MAX_ITEMS);
        for (AlmEntityPage.AlmEntity e : entities.page(project, "defects", query).entities()) {
            e.id().ifPresent(k -> byId.put(k, e));
        }
        List<Item> items = new ArrayList<>();
        for (String id : ids) {
            AlmEntityPage.AlmEntity e = byId.get(id);
            // OTA found it but REST did not return it: keep the id rather than silently shorten ALM's answer.
            items.add(e == null ? new Item(id, null, null, null)
                    : new Item(id, e.first("name").orElse(null), e.first("status").orElse(null),
                            e.first("severity").orElse(null)));
        }
        return items;
    }
}
