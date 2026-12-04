package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Test Lab reads that span test sets. GET only. */
@RestController
@RequestMapping("/api/testlab")
public class TestLabController {

    private final TestLabService testLab;
    private final AlmCredentials credentials;

    public TestLabController(TestLabService testLab, AlmCredentials credentials) {
        this.testLab = testLab;
        this.credentials = credentials;
    }

    /** Every test instance in every test set under a test-set folder, sub-folders included. */
    @GetMapping("/folders/{id}/instances")
    public TestLabService.FolderInstances folderInstances(@PathVariable String id,
            @RequestParam(required = false) String project) {
        return testLab.folderInstances(resolve(project), id);
    }

    @ExceptionHandler(AlmAccessPolicy.AccessDeniedException.class)
    public ResponseEntity<Map<String, String>> denied(AlmAccessPolicy.AccessDeniedException e) {
        return ResponseEntity.status(403)
                .body(Map.of("error", "access-denied", "detail", "This project is not enrolled."));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "bad-request", "detail", e.getMessage()));
    }

    /** A read refused for size (more rows than one request reads): say so, rather than a bare 500. */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> tooBig(IllegalStateException e) {
        // Only pageAll's size refusal is a "too large"; any other state failure is ALM's, and says so.
        if (e.getMessage() == null || !e.getMessage().contains("matching rows")) {
            return ResponseEntity.status(502).body(Map.of("error", "upstream", "detail",
                    "ALM could not answer this read. Try again in a moment."));
        }
        return ResponseEntity.status(422).body(Map.of("error", "too-large", "detail",
                "This folder holds more test instances than one view reads (" + TestLabService.MAX_INSTANCES
                        + "). Open a sub-folder or a test set instead."));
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
