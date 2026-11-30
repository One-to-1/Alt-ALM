package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * The generator's safety model in one place (data-generator-spec §2), checked before any ALM call.
 *
 * <p>Four gates, in this order, each a hard refusal rather than a warning:
 * <ol>
 *   <li><strong>The generator allowlist</strong> ({@code alt-alm.generator.allowed-projects}) —
 *       empty by default, so a fresh deployment refuses everything.</li>
 *   <li><strong>Enrolment</strong> — the project must be one this BFF may write at all.</li>
 *   <li><strong>The non-sandbox switch</strong> — off by default: eight of the nine enrolled
 *       projects are other teams' live projects.</li>
 *   <li><strong>The execute switch</strong> — off by default, so planning and dry-run work but
 *       nothing is written. Checked only by {@link #permit}, never for a preview.</li>
 * </ol>
 *
 * <p>{@link #permit} is the only place a {@link WritePermit} is made, and it also refuses a run
 * whose digest differs from the one the operator previewed — so what executes is exactly what was
 * shown, never a re-resolution against metadata that changed in between.
 *
 * <p>Makes no ALM call of its own: a refused plan costs zero requests (acceptance criterion 1).
 */
@Component
public class GeneratorGate {

    private final GeneratorProperties props;
    private final AlmAccessPolicy policy;
    private final Set<AlmProjectRef> allowed;

    public GeneratorGate(GeneratorProperties props, AlmAccessPolicy policy) {
        this.props = props;
        this.policy = policy;
        this.allowed = Collections.unmodifiableSet(resolveAllowlist(props.getAllowedProjects(), policy));
        if (props.getPrefix() == null || !props.getPrefix().matches("^ALTALM-[A-Z0-9-]+$")) {
            // The provenance marker is what cleanup and every human search key on; one that does not
            // start ALTALM- would make generated records indistinguishable from real ones.
            throw new IllegalStateException(
                    "alt-alm.generator.prefix must match ^ALTALM-[A-Z0-9-]+$ (upper-case letters, digits, hyphens)");
        }
        if (props.getMaxRowsPerRun() < 1) {
            throw new IllegalStateException("alt-alm.generator.max-rows-per-run must be at least 1");
        }
    }

    /**
     * Fails startup on an allowlist entry that is malformed or names a project this BFF has not
     * enrolled — a generator target nobody can reach is a typo, and a silent one would read as
     * "allowlisted" while every run is refused. Messages name the property and the position, never
     * the value: entries identify other teams' projects.
     */
    private static Set<AlmProjectRef> resolveAllowlist(List<String> entries, AlmAccessPolicy policy) {
        Set<AlmProjectRef> out = new LinkedHashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            String raw = entries.get(i) == null ? "" : entries.get(i).trim();
            if (raw.isEmpty()) {
                continue;
            }
            AlmProjectRef ref;
            if (raw.equals(GeneratorProperties.SANDBOX)) {
                ref = policy.sandbox();
            } else {
                try {
                    ref = AlmProjectRef.parse(raw);
                } catch (IllegalArgumentException e) {
                    throw new IllegalStateException("alt-alm.generator.allowed-projects[" + i
                            + "] must be 'DOMAIN/PROJECT' or '" + GeneratorProperties.SANDBOX + "'");
                }
            }
            if (!policy.readableProjects().contains(ref)) {
                throw new IllegalStateException("alt-alm.generator.allowed-projects[" + i
                        + "] names a project that is not enrolled in alt-alm.alm.readable-projects");
            }
            out.add(ref);
        }
        return out;
    }

    /**
     * Gates 1–3: may this project be planned against (previewed) at all?
     *
     * @return the project, for chaining
     * @throws GeneratorRefusedException naming the first gate that failed
     */
    public AlmProjectRef requirePlannable(AlmProjectRef project) {
        if (project == null || !allowed.contains(project)) {
            throw refused(Refusal.Code.NOT_ALLOWLISTED, project,
                    "is not on alt-alm.generator.allowed-projects");
        }
        if (!policy.isWritable(project)) {
            throw refused(Refusal.Code.NOT_ENROLLED, project, "is not enrolled for writes");
        }
        if (!policy.isSandbox(project) && !props.isAllowNonSandbox()) {
            throw refused(Refusal.Code.NON_SANDBOX, project,
                    "is not the sandbox, and alt-alm.generator.allow-non-sandbox is off");
        }
        return project;
    }

    /**
     * All four gates plus the digest check: the only way to obtain a {@link WritePermit}.
     *
     * @param previewedDigest the digest the operator saw in the dry-run preview
     * @param currentDigest   the digest of the run as resolved now
     */
    public WritePermit permit(AlmProjectRef project, String runId, String previewedDigest, String currentDigest) {
        requirePlannable(project);
        if (!props.isExecuteEnabled()) {
            throw refused(Refusal.Code.EXECUTE_DISABLED, project,
                    "dry-run only: alt-alm.generator.execute-enabled is off");
        }
        if (runId == null || runId.isBlank()) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_INVALID, "a run id is required");
        }
        if (previewedDigest == null || !previewedDigest.equals(currentDigest)) {
            throw new GeneratorRefusedException(Refusal.Code.PLAN_CHANGED,
                    "the run no longer matches the preview that was approved — preview it again");
        }
        return new WritePermit(project, runId, currentDigest);
    }

    /** Whether execution is switched on — for the UI, which must not offer Run when it is not. */
    public boolean executeEnabled() {
        return props.isExecuteEnabled();
    }

    /** The allowlist as resolved at startup (pseudonymise before showing). */
    public Set<AlmProjectRef> allowedProjects() {
        return allowed;
    }

    public GeneratorProperties properties() {
        return props;
    }

    private static GeneratorRefusedException refused(Refusal.Code code, AlmProjectRef project, String what) {
        String who = project == null ? "No project" : project.pseudonym();
        return new GeneratorRefusedException(code, who + " " + what);
    }
}
