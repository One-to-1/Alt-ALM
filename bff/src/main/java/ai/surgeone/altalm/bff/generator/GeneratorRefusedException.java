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

    public Refusal refusal() {
        return refusal;
    }
}
