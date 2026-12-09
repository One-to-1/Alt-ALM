package ai.surgeone.altalm.bff.ota;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * The BFF's side of the OTA sidecar (ADR 0003, {@code ota-sidecar/}): a loopback process the BFF calls, never
 * ALM. Absent unless {@code alt-alm.ota.sidecar-url} is set - every OTA-backed feature degrades to "not
 * available here" rather than failing.
 *
 * <p>Lives outside the {@code api} package on purpose: {@code ApiIsReadOnlyTest} refuses an HTTP client there,
 * because there it would mean an ALM call bypassing the read and write clients. This one talks to the sidecar.
 */
@Component
public class OtaSidecarClient {

    /** What a call came back with. {@code status} 0 means the sidecar could not be reached at all. */
    public record Outcome(int status, String body) {
        public boolean ok() {
            return status == 200;
        }
    }

    private final String base;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public OtaSidecarClient(@Value("${alt-alm.ota.sidecar-url:}") String base) {
        String b = base == null ? "" : base.trim();
        this.base = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    public boolean configured() {
        return !base.isEmpty();
    }

    /**
     * ALM's Find Similar Defects (probe 59), read-only: {@code {ratio, ids}} in ALM's order. Exactly one of {@code id}
     * (similar to that defect, itself excluded) and {@code text} (free text over summaries and descriptions).
     */
    public Outcome similarDefects(AlmProjectRef project, String id, String text, int ratio) {
        String query = "domain=" + enc(project.domain()) + "&project=" + enc(project.project()) + "&ratio=" + ratio
                + (id != null ? "&id=" + enc(id) : "&text=" + enc(text));
        return send(HttpRequest.newBuilder(URI.create(base + "/similar-defects?" + query))
                .timeout(Duration.ofMinutes(2)).GET().build());
    }

    /**
     * ALM's defect Age graph, built by ALM over OTA (probe 66), read-only: {@code {columns, rows:[{name, cells}],
     * total}}. {@code groupBy} and each condition's key are PHYSICAL column names; conditions are in ALM's own filter
     * grammar, keyed in the order given.
     */
    public Outcome ageGraph(AlmProjectRef project, String groupBy, java.util.Map<String, String> conditions) {
        StringBuilder query = new StringBuilder("domain=" + enc(project.domain()) + "&project="
                + enc(project.project()));
        if (groupBy != null && !groupBy.isBlank()) {
            query.append("&groupBy=").append(enc(groupBy));
        }
        conditions.forEach((field, cond) -> query.append("&field=").append(enc(field)).append("&cond=")
                .append(enc(cond)));
        return send(HttpRequest.newBuilder(URI.create(base + "/age-graph?" + query))
                .timeout(Duration.ofMinutes(2)).GET().build());
    }

    /**
     * ALM's Progress or Trend graph, built by ALM over OTA's GraphBuilder (probe 66), read-only: {@code {startDate,
     * columns, rows:[{name, cells}], total}}, a row per day from {@code startDate}. {@code type} is {@code progress} or
     * {@code trend}; {@code module} one of {@code defect requirement test test-instance}.
     */
    public Outcome timeGraph(AlmProjectRef project, String type, String module, String groupBy,
                             java.time.LocalDate since, java.util.Map<String, String> conditions) {
        StringBuilder query = new StringBuilder("domain=" + enc(project.domain()) + "&project="
                + enc(project.project()) + "&type=" + enc(type) + "&module=" + enc(module) + "&since=" + since);
        if (groupBy != null && !groupBy.isBlank()) {
            query.append("&groupBy=").append(enc(groupBy));
        }
        conditions.forEach((field, cond) -> query.append("&field=").append(enc(field)).append("&cond=")
                .append(enc(cond)));
        return send(HttpRequest.newBuilder(URI.create(base + "/time-graph?" + query))
                .timeout(Duration.ofMinutes(3)).GET().build());
    }

    /** ALM's Business Models (probe 67), read-only: {@code {models:[{BPMM_ID, BPMM_NAME, ...}]}}. */
    public Outcome bpmModels(AlmProjectRef project) {
        String query = "domain=" + enc(project.domain()) + "&project=" + enc(project.project());
        return send(HttpRequest.newBuilder(URI.create(base + "/bpm-models?" + query))
                .timeout(Duration.ofMinutes(2)).GET().build());
    }

    /** One Business Model with its elements and paths (probe 67), read-only. */
    public Outcome bpmModel(AlmProjectRef project, String id) {
        String query = "domain=" + enc(project.domain()) + "&project=" + enc(project.project()) + "&id=" + enc(id);
        return send(HttpRequest.newBuilder(URI.create(base + "/bpm-model?" + query))
                .timeout(Duration.ofMinutes(2)).GET().build());
    }

    /**
     * ALM's Libraries (probe 71), read-only: {@code {folders:[...], libraries:[{..., parts:[...], baselines:[...]}]}}.
     * The sidecar lists each library's parts and baselines through a filter on the owning id.
     */
    public Outcome libraries(AlmProjectRef project) {
        String query = "domain=" + enc(project.domain()) + "&project=" + enc(project.project());
        // 3 minutes: on the office server one call took 17-92 s per project (2026-12-09), most of it OTA's connect.
        return send(HttpRequest.newBuilder(URI.create(base + "/libraries?" + query))
                .timeout(Duration.ofMinutes(3)).GET().build());
    }

    /** The sidecar's own {@code GET /health}: process bitness and whether the OTA client is registered. */
    public Outcome health() {
        return send(HttpRequest.newBuilder(URI.create(base + "/health")).timeout(Duration.ofSeconds(5)).GET().build());
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private Outcome send(HttpRequest request) {
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return new Outcome(response.statusCode(), response.body());
        } catch (IOException e) {
            return new Outcome(0, "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(0, "");
        }
    }

    /**
     * Has the sidecar read the project's RBQM policy over OTA and write it into its policy dir - which must be the
     * BFF's {@code alt-alm.rbt.policy-dir}; {@code RbtPolicyStore} reads the file on every call, so no reload.
     * Read-only in ALM.
     */
    public Outcome refreshRbtPolicy(AlmProjectRef project) {
        String query = "domain=" + enc(project.domain()) + "&project=" + enc(project.project());
        return send(HttpRequest.newBuilder(URI.create(base + "/rbt-policy?" + query))
                .timeout(Duration.ofMinutes(2))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build());
    }
}
