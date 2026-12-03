package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Business Models (probe 67): folders over REST, models over the OTA sidecar. GET only. */
@RestController
@RequestMapping("/api/business-models")
public class BusinessModelController {

    private final BusinessModelService models;
    private final AlmCredentials credentials;

    public BusinessModelController(BusinessModelService models, AlmCredentials credentials) {
        this.models = models;
        this.credentials = credentials;
    }

    @GetMapping("/tree")
    public BusinessModelService.Tree tree(@RequestParam(required = false) String project) {
        return models.tree(resolve(project));
    }

    @GetMapping("/{id}")
    public BusinessModelService.Detail model(@PathVariable String id, @RequestParam(required = false) String project) {
        return models.model(resolve(project), id);
    }

    /** 503 with the reason: the module needs the sidecar, which is absent or not answering. */
    @ExceptionHandler(BusinessModelService.Unavailable.class)
    public ResponseEntity<Map<String, String>> unavailable(BusinessModelService.Unavailable e) {
        return ResponseEntity.status(503).body(Map.of("error", "needs-ota-sidecar", "detail", e.getMessage()));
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

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> failed(IllegalStateException e) {
        return ResponseEntity.status(502).body(Map.of("error", "ota-failed", "detail", e.getMessage()));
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
