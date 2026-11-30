package ai.surgeone.altalm.bff.generator;

/** Carries a {@link Refusal} out of the engine. Thrown before any write call is constructed. */
public final class GeneratorRefusedException extends RuntimeException {

    private final Refusal refusal;

    public GeneratorRefusedException(Refusal refusal) {
        super(refusal.code() + ": " + refusal.detail());
        this.refusal = refusal;
    }

    public GeneratorRefusedException(Refusal.Code code, String detail) {
        this(new Refusal(code, detail));
    }

    /**
     * A refusal caused by a failed read. The cause is kept for diagnosis only: ⚠️ an upstream
     * exception's message may carry the request URL, and so the real domain and project — never
     * render {@link #getCause()} to a user or a committed artefact. The refusal's own detail is
     * pseudonymous.
     */
    public GeneratorRefusedException(Refusal.Code code, String detail, Throwable cause) {
        super(code + ": " + (detail == null ? "" : detail), cause);
        this.refusal = new Refusal(code, detail);
    }

    public Refusal refusal() {
        return refusal;
    }
}
