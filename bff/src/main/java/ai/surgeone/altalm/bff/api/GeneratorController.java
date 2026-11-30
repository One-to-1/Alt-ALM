package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.generator.GeneratorRefusedException;
import ai.surgeone.altalm.bff.generator.GeneratorService;
import ai.surgeone.altalm.bff.generator.Refusal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The record generator over HTTP (P4a S5) — {@code /api/generator}.
 *
 * <p>Every route reaches ALM through {@link GeneratorService}, whose writes go through
 * {@code GeneratorWriter} → {@code RecordService} → {@code AlmWriteClient}; {@code ApiIsReadOnlyTest}
 * asserts that route exists. Every POST is behind {@code RequestOriginGuard}, so a cross-site page
 * cannot start a run or a cleanup.
 *
 * <p>⚠️ There is no login on the office deployment, so anyone who can reach this BFF can call these
 * routes. The guards are server-side and none of them is this class: the generator allowlist, the
 * execute switch, the run-size cap, and the digest echo — a run or cleanup executes only with the
 * digest of a preview somebody was shown.
 *
 * <h2>Status codes</h2>
 * <ul>
 *   <li>{@code 202} — a run was queued; poll {@code GET /runs/{runId}}.</li>
 *   <li>{@code 403 access-denied} — a gate refused: not allowlisted, not enrolled, non-sandbox,
 *       execute switched off, or a run made in another project. Zero ALM requests were made.</li>
 *   <li>{@code 400 bad-request} — the plan is invalid, the seed is missing, or the run no longer
 *       matches the approved preview (PLAN_CHANGED: preview again).</li>
 *   <li>{@code 409 run-in-progress} — one job at a time; or the run id is already used.</li>
 *   <li>{@code 503 alm-unavailable} — the project's metadata or tree roots could not be read.</li>
 * </ul>
 * Refusal bodies carry {@code code} (the {@link Refusal.Code}) for the UI to branch on, and a
 * {@code detail} that starts with it.
 */
@RestController
@RequestMapping("/api/generator")
public class GeneratorController {

    private final GeneratorService service;
    private final AlmAccessPolicy policy;

    public GeneratorController(GeneratorService service, AlmAccessPolicy policy) {
        this.service = service;
        this.policy = policy;
    }

    /** What the generator will do for this project. No ALM call. */
    @GetMapping("/config")
    public GeneratorDto.ConfigResponse config(@RequestParam String domain, @RequestParam String project) {
        AlmProjectRef p = new AlmProjectRef(domain, project);
        GeneratorService.Config c = service.config(p);
        return new GeneratorDto.ConfigResponse(target(p), c.plannable(), c.executable(),
                GeneratorDto.RefusalDto.of(c.refusal()), c.prefix(), c.maxRowsPerRun());
    }

    /** A dry run. Reads only; a refused plan costs zero ALM requests. */
    @PostMapping("/preview")
    public GeneratorDto.PreviewResponse preview(@RequestBody GeneratorDto.PlanDto plan) {
        if (plan == null) {
            throw new IllegalArgumentException("a plan is required");
        }
        GeneratorService.Previewed p = service.preview(plan.toPlan());
        return new GeneratorDto.PreviewResponse(target(p.project()), GeneratorDto.PlanDto.of(p.plan()),
                p.preview());
    }

    /** Starts a previewed run. Every refusal is this response; the run itself is in the background. */
    @PostMapping("/runs")
    public ResponseEntity<GeneratorDto.Accepted> start(@RequestBody GeneratorDto.StartRequest request) {
        if (request == null || request.plan() == null) {
            throw new IllegalArgumentException("a plan is required");
        }
        String runId = service.start(request.plan().toPlan(), request.runId(), request.previewedDigest());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new GeneratorDto.Accepted(runId));
    }

    @GetMapping("/runs/{runId}")
    public GeneratorDto.ProgressResponse status(@PathVariable String runId) {
        return GeneratorDto.ProgressResponse.of(service.status(runId));
    }

    /** Continues a halted or interrupted run, re-checked against its manifest and the project. */
    @PostMapping("/runs/{runId}/resume")
    public ResponseEntity<GeneratorDto.Accepted> resume(@PathVariable String runId,
                                                        @RequestParam String domain,
                                                        @RequestParam String project) {
        String id = service.resume(new AlmProjectRef(domain, project), runId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new GeneratorDto.Accepted(id));
    }

    /**
     * Previews ({@code execute: false}) or executes the removal of one run's records. Executing needs
     * the preview's digest, and deletes only if a fresh preview still has it.
     */
    @PostMapping("/runs/{runId}/cleanup")
    public GeneratorDto.CleanupResponse cleanup(@PathVariable String runId, @RequestParam String domain,
                                                @RequestParam String project,
                                                @RequestBody GeneratorDto.CleanupRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("a cleanup request is required");
        }
        AlmProjectRef p = new AlmProjectRef(domain, project);
        GeneratorService.Cleanup c = service.cleanup(p, runId, request.parsedMode(), request.executes(),
                request.previewedDigest());
        return GeneratorDto.CleanupResponse.of(target(p), c.preview(), c.result());
    }

    private GeneratorDto.Target target(AlmProjectRef p) {
        return GeneratorDto.Target.of(p, policy.isSandbox(p));
    }

    // ---- errors -------------------------------------------------------------------------------

    /**
     * A refusal, mapped by code. The body's {@code error} is one the SPA's {@code toApiError} already
     * recognises; {@code code} is for the generator panel to branch on. Details are pseudonymous by
     * {@link Refusal}'s contract.
     */
    @ExceptionHandler(GeneratorRefusedException.class)
    public ResponseEntity<Map<String, Object>> refused(GeneratorRefusedException e) {
        Refusal r = e.refusal();
        HttpStatus status;
        String error;
        switch (r.code()) {
            case NOT_ALLOWLISTED, NOT_ENROLLED, NON_SANDBOX, EXECUTE_DISABLED, PROJECT_MISMATCH -> {
                status = HttpStatus.FORBIDDEN;
                error = "access-denied";
            }
            case PLAN_INVALID, MISSING_SEED, PLAN_CHANGED -> {
                status = HttpStatus.BAD_REQUEST;
                error = "bad-request";
            }
            case RUN_IN_PROGRESS, RUN_EXISTS -> {
                status = HttpStatus.CONFLICT;
                error = "run-in-progress";
            }
            case METADATA_UNAVAILABLE, ROOT_UNRESOLVED -> {
                status = HttpStatus.SERVICE_UNAVAILABLE;
                error = "alm-unavailable";
            }
            default -> throw new IllegalStateException("unmapped refusal " + r.code());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        body.put("code", r.code().name());
        body.put("detail", r.code() + ": " + r.detail());
        return ResponseEntity.status(status).body(body);
    }

    @ExceptionHandler(AlmReadRetry.ReadFailedException.class)
    public ResponseEntity<Map<String, Object>> upstreamFailed(AlmReadRetry.ReadFailedException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "alm-unavailable", "almStatus", e.status(),
                        "detail", "ALM returned a server error on a read after retries"));
    }

    @ExceptionHandler(GeneratorService.NoSuchRunException.class)
    public ResponseEntity<Map<String, String>> noSuchRun(GeneratorService.NoSuchRunException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "not-found", "detail", e.getMessage()));
    }

    /** The policy's message names a pseudonym, so a 403 cannot be used to enumerate the tenant. */
    @ExceptionHandler(AlmAccessPolicy.AccessDeniedException.class)
    public ResponseEntity<Map<String, String>> denied(AlmAccessPolicy.AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "access-denied", "detail", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", "bad-request", "detail", String.valueOf(e.getMessage())));
    }
}
