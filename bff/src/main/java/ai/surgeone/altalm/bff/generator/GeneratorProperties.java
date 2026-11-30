package ai.surgeone.altalm.bff.generator;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The record generator's own switches ({@code alt-alm.generator.*}). Every default is the safe one.
 *
 * <p>⚠️ These are the generator's <strong>only</strong> guard on the office deployment: there is no
 * login, so anyone who can open Alt-ALM can reach the generator (data-generator-spec §0). So the
 * defaults refuse everything, and turning the generator on is two separate, deliberate settings —
 * a project on {@link #allowedProjects} <em>and</em> {@link #executeEnabled}.
 */
@ConfigurationProperties(prefix = "alt-alm.generator")
public class GeneratorProperties {

    /** The symbolic allowlist entry meaning "the project the credentials name". */
    public static final String SANDBOX = "@sandbox";

    /**
     * Projects the generator may plan against, as {@code DOMAIN/PROJECT} or {@link #SANDBOX}.
     * Separate from enrolment ({@code alt-alm.alm.readable-projects}) on purpose: being able to edit
     * a project in the UI is not consent to fill it with synthetic records. <strong>Empty refuses
     * everything.</strong> Real project names belong in a git-ignored local file, never here.
     */
    private List<String> allowedProjects = new ArrayList<>();

    /**
     * Whether an allowlisted project other than the sandbox may be targeted at all. Off: eight of
     * the nine enrolled projects are other teams' live projects.
     */
    private boolean allowNonSandbox = false;

    /** Whether a previewed run may actually be executed. Off means dry-run only, everywhere. */
    private boolean executeEnabled = false;

    /** The provenance marker every generated name starts with. Must start {@code ALTALM-}. */
    private String prefix = "ALTALM-GEN";

    /** Where run manifests are written (write-ahead logs, one per run). Git-ignored. */
    private Path manifestDir = Path.of("generator-runs");

    /** Upper bound on rows in one run — plan validation refuses more. */
    private int maxRowsPerRun = 500;

    public List<String> getAllowedProjects() {
        return allowedProjects;
    }

    public void setAllowedProjects(List<String> allowedProjects) {
        this.allowedProjects = allowedProjects == null ? new ArrayList<>() : allowedProjects;
    }

    public boolean isAllowNonSandbox() {
        return allowNonSandbox;
    }

    public void setAllowNonSandbox(boolean allowNonSandbox) {
        this.allowNonSandbox = allowNonSandbox;
    }

    public boolean isExecuteEnabled() {
        return executeEnabled;
    }

    public void setExecuteEnabled(boolean executeEnabled) {
        this.executeEnabled = executeEnabled;
    }

    public String getPrefix() {
        return prefix;
    }

    public void setPrefix(String prefix) {
        this.prefix = prefix;
    }

    public Path getManifestDir() {
        return manifestDir;
    }

    public void setManifestDir(Path manifestDir) {
        this.manifestDir = manifestDir;
    }

    public int getMaxRowsPerRun() {
        return maxRowsPerRun;
    }

    public void setMaxRowsPerRun(int maxRowsPerRun) {
        this.maxRowsPerRun = maxRowsPerRun;
    }
}
