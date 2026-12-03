package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Finds a project's {@link RbtPolicy} file in {@code alt-alm.rbt.policy-dir}.
 *
 * <p>One file per project, named {@code DOMAIN__PROJECT.json} with anything outside {@code [A-Za-z0-9_.-]}
 * replaced by {@code _} — the name {@code rbt-policy-export.ps1} writes. The directory lives outside the
 * repository because the file names are project names (CLAUDE.md: they never enter the repo).
 *
 * <p>Read on every request, not cached: the file is tiny, analysis is rare, and re-exporting after an admin
 * changes the policy then takes effect without a restart.
 */
@Component
public class RbtPolicyStore {

    /** Why a project has no usable policy — said to the user, never a silent fallback to someone's defaults. */
    public sealed interface Lookup permits Found, Missing {
    }

    public record Found(RbtPolicy policy) implements Lookup {
    }

    public record Missing(String reason) implements Lookup {
    }

    private final String dir;

    public RbtPolicyStore(@Value("${alt-alm.rbt.policy-dir:}") String dir) {
        this.dir = dir == null ? "" : dir.trim();
    }

    public Lookup forProject(AlmProjectRef project) {
        if (dir.isEmpty()) {
            return new Missing("No risk-analysis policy directory is configured (alt-alm.rbt.policy-dir). "
                    + "ALM keeps the policy where only its desktop API can read it; read it with the OTA sidecar "
                    + "(ota-sidecar/, writing into that directory).");
        }
        Path file = Path.of(dir).resolve(fileName(project));
        if (!Files.isRegularFile(file)) {
            return new Missing("This project's risk-analysis policy has not been exported yet. "
                    + "Use Read policy from ALM (needs the OTA sidecar), or run the sidecar's export for it.");
        }
        try {
            return new Found(RbtPolicy.parse(Files.readString(file, StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException e) {
            return new Missing("This project's risk-analysis policy file could not be read: " + e.getMessage());
        }
    }

    static String fileName(AlmProjectRef project) {
        return (project.domain() + "__" + project.project()).replaceAll("[^A-Za-z0-9_.-]", "_") + ".json";
    }
}
