package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import java.util.Objects;

/**
 * Proof that {@link GeneratorGate} approved writing one previewed run into one project.
 *
 * <p>The constructor is package-private and called only by {@link GeneratorGate#permit} — a test
 * ({@code GeneratorIsGatedTest}) fails the build if {@code new WritePermit(} appears anywhere else.
 * Every generator write method takes one, so a write that skipped the gate does not compile rather
 * than merely being discouraged.
 */
public final class WritePermit {

    private final AlmProjectRef project;
    private final String runId;
    private final String digest;

    WritePermit(AlmProjectRef project, String runId, String digest) {
        this.project = Objects.requireNonNull(project, "project");
        this.runId = Objects.requireNonNull(runId, "runId");
        this.digest = Objects.requireNonNull(digest, "digest");
    }

    public AlmProjectRef project() {
        return project;
    }

    public String runId() {
        return runId;
    }

    /** The digest of the preview the operator approved — execution must match it exactly. */
    public String digest() {
        return digest;
    }

    @Override
    public String toString() {
        return "WritePermit[" + project.pseudonym() + ", run " + runId + "]";
    }
}
