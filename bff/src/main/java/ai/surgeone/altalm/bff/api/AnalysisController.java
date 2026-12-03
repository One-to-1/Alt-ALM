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

/** Analysis View (#124, probe 61) and Dashboard View (#125, probe 65), over REST. GET only. */
@RestController
@RequestMapping("/api/analysis")
public class AnalysisController {

    private final AnalysisService analysis;
    private final AnalysisGraphService graphs;
    private final DashboardService dashboards;
    private final AlmCredentials credentials;

    public AnalysisController(AnalysisService analysis, AnalysisGraphService graphs, DashboardService dashboards,
            AlmCredentials credentials) {
        this.analysis = analysis;
        this.graphs = graphs;
        this.dashboards = dashboards;
        this.credentials = credentials;
    }

    @GetMapping("/tree")
    public AnalysisService.Tree tree(@RequestParam(required = false) String project) {
        return analysis.tree(resolve(project));
    }

    @GetMapping("/items/{id}")
    public ResponseEntity<AnalysisService.Detail> item(@PathVariable String id,
            @RequestParam(required = false) String project) {
        return analysis.detail(resolve(project), id).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** A Summary graph's counts, by ALM's own group-by. 422 with the reason when it cannot be drawn faithfully. */
    @GetMapping("/items/{id}/graph")
    public ResponseEntity<AnalysisGraphService.Graph> graph(@PathVariable String id,
            @RequestParam(required = false) String project) {
        try {
            return ResponseEntity.ok(graphs.draw(resolve(project), id));
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** Dashboard View: its folders and pages. */
    @GetMapping("/dashboards/tree")
    public DashboardService.Tree dashboardTree(@RequestParam(required = false) String project) {
        return dashboards.tree(resolve(project));
    }

    /** One dashboard page and its cells; each cell is drawn through {@code /items/{id}/graph}. */
    @GetMapping("/dashboards/pages/{id}")
    public ResponseEntity<DashboardService.PageDetail> dashboardPage(@PathVariable String id,
            @RequestParam(required = false) String project) {
        return dashboards.page(resolve(project), id).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @ExceptionHandler(AnalysisGraphService.Unsupported.class)
    public ResponseEntity<Map<String, String>> unsupported(AnalysisGraphService.Unsupported e) {
        return ResponseEntity.status(422).body(Map.of("error", "unsupported", "detail", e.getMessage()));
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
