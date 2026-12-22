package ai.surgeone.altalm.bff.generator;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The record generator's own switches ({@code alt-alm.generator.*}). Every default is the safe one.
 *
 * <p>⚠️ These are the generator's <strong>only</strong> guard on the office deployment: there is no
 * login, so anyone who can open Alt-ALM can reach the generator (data-generator-spec §0). So the
 * defaults refuse to write, and turning the generator on is {@link #executeEnabled}. It has no project restriction
 * of its own since 2026-12-22 (user): any project Alt-ALM may write is a target. {@code allowed-projects} (removed
 * 2026-12-03) and {@code allow-non-sandbox} (removed 2026-12-22) are ignored if a properties file still sets them.
 */
@ConfigurationProperties(prefix = "alt-alm.generator")
public class GeneratorProperties {

    /** Whether a previewed run may actually be executed. Off means dry-run only, everywhere. */
    private boolean executeEnabled = false;

    /** The provenance marker every generated name starts with. Must start {@code ALTALM-}. */
    private String prefix = "ALTALM-GEN";

    /** Where run manifests are written (write-ahead logs, one per run). Git-ignored. */
    private Path manifestDir = Path.of("generator-runs");

    /** Upper bound on rows in one run — plan validation refuses more. */
    private int maxRowsPerRun = 500;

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
