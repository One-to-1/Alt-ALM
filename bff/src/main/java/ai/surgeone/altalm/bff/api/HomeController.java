package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** My Homepage (P7b). GET only. */
@RestController
@RequestMapping("/api/home")
public class HomeController {

    private final HomeService home;
    private final SchemaService schemas;
    private final QualityService quality;
    private final AlmCredentials credentials;
    private final HealthService health;

    public HomeController(HomeService home, SchemaService schemas, QualityService quality,
            AlmCredentials credentials, HealthService health) {
        this.health = health;
        this.home = home;
        this.schemas = schemas;
        this.quality = quality;
        this.credentials = credentials;
    }

    /** Connection health: ALM for this project, the session pool, recent ALM errors, the add-on, generator runs. */
    @GetMapping("/health")
    public HealthService.Health health(@RequestParam(required = false) String project) {
        return health.check(resolve(project));
    }

    /** Data-quality checks: orphans, duplicate names, empty required fields. Reads every checked collection once. */
    @GetMapping("/quality")
    public QualityService.Report quality(@RequestParam(required = false) String project) {
        return quality.check(resolve(project));
    }

    /** One project's customization as a comparable snapshot (schema drift). {@code fresh} re-reads ALM. */
    @GetMapping("/schema")
    public SchemaService.Schema schema(@RequestParam(required = false) String project,
            @RequestParam(defaultValue = "false") boolean fresh) {
        return schemas.snapshot(resolve(project), fresh);
    }

    /** One project's record counts per collection, read live (probe 69). The SPA asks once per enrolled project. */
    @GetMapping("/census")
    public HomeService.Census census(@RequestParam(required = false) String project) {
        return home.census(resolve(project));
    }

    /** A check's starting point: newest last-modified and the ids, per collection, in ALM's clock. */
    @GetMapping("/marker")
    public HomeService.Marker marker(@RequestParam(required = false) String project) {
        return home.marker(resolve(project));
    }

    /** One collection's rows modified at or after {@code since} (ALM server time, 'yyyy-MM-dd HH:mm:ss'). */
    @GetMapping("/changes")
    public HomeService.Changes changes(@RequestParam(required = false) String project,
            @RequestParam String collection, @RequestParam String since) {
        return home.changes(resolve(project), collection, since);
    }

    /** The newest rows of every collection: the recent-changes feed. */
    @GetMapping("/recent")
    public java.util.List<HomeService.Changes> recent(@RequestParam(required = false) String project,
            @RequestParam(defaultValue = "20") int limit) {
        return home.recent(resolve(project), limit);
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
