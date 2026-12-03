package ai.surgeone.altalm.bff.generator;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The record generator's own switches ({@code alt-alm.generator.*}). Every default is the safe one.
 *
 * <p>⚠️ These are the generator's <strong>only</strong> guard on the office deployment: there is no
 * login, so anyone who can open Alt-ALM can reach the generator (data-generator-spec §0). So the
 * defaults refuse everything, and turning the generator on is two separate, deliberate settings —
 * an enrolled project ({@code alt-alm.alm.readable-projects}) <em>and</em> {@link #executeEnabled}. The generator's
 * own allowlist ({@code alt-alm.generator.allowed-projects}) was REMOVED on 2026-12-03 (user): enrolment is the one
 * list, and a leftover {@code allowed-projects} line in a properties file is ignored.
 */
@ConfigurationProperties(prefix = "alt-alm.generator")
public class GeneratorProperties {

    /**
     * Whether an allowlisted project other than the sandbox may be targeted at all. <strong>On by
     * default since 2026-11-30</strong> (user: the ALM instance is dev/qa/test, "all projects are
     * writable"), so enrolment alone decides. Set it false to pin the generator to the sandbox
     * whatever the allowlist says.
     */
    private boolean allowNonSandbox = true;

    /** Whether a previewed run may actually be executed. Off means dry-run only, everywhere. */
    private boolean executeEnabled = false;

    /** The provenance marker every generated name starts with. Must start {@code ALTALM-}. */
    private String prefix = "ALTALM-GEN";

    /** Where run manifests are written (write-ahead logs, one per run). Git-ignored. */
    private Path manifestDir = Path.of("generator-runs");

    /** Upper bound on rows in one run — plan validation refuses more. */
    private int maxRowsPerRun = 500;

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
