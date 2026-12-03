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
     * Has the sidecar read the project's RBQM policy over OTA and write it into its policy dir - which must be the
     * BFF's {@code alt-alm.rbt.policy-dir}; {@code RbtPolicyStore} reads the file on every call, so no reload.
     * Read-only in ALM.
     */
    public Outcome refreshRbtPolicy(AlmProjectRef project) {
        String query = "domain=" + URLEncoder.encode(project.domain(), StandardCharsets.UTF_8)
                + "&project=" + URLEncoder.encode(project.project(), StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/rbt-policy?" + query))
                .timeout(Duration.ofMinutes(2))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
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
}
