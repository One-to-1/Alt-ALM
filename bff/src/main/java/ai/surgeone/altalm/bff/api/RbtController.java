package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.ota.OtaSidecarClient;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Risk-based testing reads (#18). The apply is {@link RecordController#applyRiskAnalysis}, where every ALM write
 * route lives ({@code ApiIsReadOnlyTest}). The one POST here, {@link #refreshPolicy}, writes nothing to ALM - it
 * asks the OTA sidecar to re-read the policy - and is the guard's single named exemption.
 */
@RestController
@RequestMapping("/api/rbt")
public class RbtController {

    private final RbtService rbt;
    private final AlmCredentials credentials;
    private final OtaSidecarClient sidecar;
    private final AlmAccessPolicy access;

    public RbtController(RbtService rbt, AlmCredentials credentials, OtaSidecarClient sidecar, AlmAccessPolicy access) {
        this.rbt = rbt;
        this.credentials = credentials;
        this.sidecar = sidecar;
        this.access = access;
    }

    /**
     * Re-read the project's RBQM policy from ALM over OTA (ADR 0003 sidecar). READ-ONLY in ALM; the sidecar writes
     * the policy file the next Analyze reads. 503 when no sidecar is configured or it cannot be reached, 502 with
     * the sidecar's (already masked) detail when OTA failed - a client/server version mismatch is the usual one.
     */
    @PostMapping("/policy/refresh")
    public ResponseEntity<String> refreshPolicy(@RequestParam(required = false) String project) {
        AlmProjectRef ref = resolve(project);
        try {
            access.checkRead(ref);
        } catch (AlmAccessPolicy.AccessDeniedException e) {
            return json(403, "{\"error\":\"project-not-enrolled\"}");
        }
        if (!sidecar.configured()) {
            return json(503, "{\"error\":\"ota-sidecar-not-configured\",\"message\":\"No OTA sidecar is configured "
                    + "(alt-alm.ota.sidecar-url), so the policy can only be exported by hand.\"}");
        }
        OtaSidecarClient.Outcome outcome = sidecar.refreshRbtPolicy(ref);
        if (outcome.status() == 0) {
            return json(503, "{\"error\":\"ota-sidecar-unreachable\",\"message\":\"The OTA sidecar is configured "
                    + "but not answering.\"}");
        }
        return json(outcome.ok() ? 200 : 502, outcome.body());
    }

    private static ResponseEntity<String> json(int status, String body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    /** Requirement type id → {@code analysis} / {@code assessment} / {@code none}. Metadata only. */
    @GetMapping("/requirement-kinds")
    public java.util.Map<String, String> kinds(@RequestParam(required = false) String project) {
        return rbt.kinds(resolve(project));
    }

    /** "Analyze" without applying: what each assessment requirement under this one would get. Writes nothing. */
    @GetMapping("/requirements/{id}/analysis")
    public RbtService.Preview analysis(@PathVariable String id, @RequestParam(required = false) String project) {
        return rbt.preview(resolve(project), id);
    }

    private AlmProjectRef resolve(String project) {
        if (project == null || project.isBlank()) {
            return AlmProjectRef.sandboxOf(credentials);
        }
        int slash = project.indexOf('/');
        if (slash <= 0 || slash == project.length() - 1) {
            throw new IllegalArgumentException("project must be 'DOMAIN/PROJECT'");
        }
        return new AlmProjectRef(project.substring(0, slash), project.substring(slash + 1));
    }
}
