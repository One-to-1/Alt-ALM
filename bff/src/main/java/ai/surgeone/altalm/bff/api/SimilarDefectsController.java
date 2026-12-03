package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Find Similar Defects (#108) over the OTA sidecar. GET only - reads in ALM. */
@RestController
@RequestMapping("/api/similar-defects")
public class SimilarDefectsController {

    private final SimilarDefectsService similar;
    private final AlmCredentials credentials;

    public SimilarDefectsController(SimilarDefectsService similar, AlmCredentials credentials) {
        this.similar = similar;
        this.credentials = credentials;
    }

    /** Defects like this one (itself excluded). */
    @GetMapping("/{id}")
    public SimilarDefectsService.Result toDefect(@PathVariable String id,
            @RequestParam(defaultValue = "50") int ratio, @RequestParam(required = false) String project) {
        return similar.find(resolve(project), id, null, ratio);
    }

    /** Defects whose summary or description is like this text - e.g. before filing a new one. */
    @GetMapping
    public SimilarDefectsService.Result toText(@RequestParam String text,
            @RequestParam(defaultValue = "50") int ratio, @RequestParam(required = false) String project) {
        return similar.find(resolve(project), null, text, ratio);
    }

    @ExceptionHandler(SimilarDefectsService.Unavailable.class)
    public ResponseEntity<Map<String, String>> unavailable(SimilarDefectsService.Unavailable e) {
        return ResponseEntity.status(503).body(Map.of("error", e.code(), "detail", e.getMessage()));
    }

    @ExceptionHandler(SimilarDefectsService.Failed.class)
    public ResponseEntity<String> failed(SimilarDefectsService.Failed e) {
        return ResponseEntity.status(502).contentType(MediaType.APPLICATION_JSON).body(e.body());
    }

    @ExceptionHandler(AlmAccessPolicy.AccessDeniedException.class)
    public ResponseEntity<Map<String, String>> denied(AlmAccessPolicy.AccessDeniedException e) {
        return ResponseEntity.status(403)
                .body(Map.of("error", "access-denied", "detail", "This project is not enrolled."));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.status(400).body(Map.of("error", "bad-request", "detail", e.getMessage()));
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
