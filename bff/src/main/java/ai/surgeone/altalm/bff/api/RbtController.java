package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Risk-based testing reads (#18). GET only — the apply is {@link RecordController#applyRiskAnalysis}, where
 * every write route lives ({@code ApiIsReadOnlyTest}).
 */
@RestController
@RequestMapping("/api/rbt")
public class RbtController {

    private final RbtService rbt;
    private final AlmCredentials credentials;

    public RbtController(RbtService rbt, AlmCredentials credentials) {
        this.rbt = rbt;
        this.credentials = credentials;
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
