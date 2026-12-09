package ai.surgeone.altalm.bff.alm.session;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The API key ALM logins use, swappable at runtime (P7c: rotating the key from the portal).
 *
 * <p>{@link AlmAuthClient} is the only reader. Everything else that needs the project or the base URL keeps using
 * {@link AlmCredentials}, whose key fields go stale after a rotation and are read by nothing.
 *
 * <p>Like {@link AlmCredentials}, nothing here renders a value: {@link Key#toString()} is redacted, and there is no
 * getter that returns the key to an HTTP response (user, 2026-12-09: "they can't read the old one").
 */
public final class AlmApiKey {

    /** A client id and its secret. */
    public record Key(String clientId, String secret) {
        public Key {
            if (clientId == null || clientId.isBlank() || secret == null || secret.isBlank()) {
                throw new IllegalArgumentException("a client id and a secret are both required");
            }
        }

        @Override
        public String toString() {
            return "Key[clientId=<redacted>, secret=<redacted>]";
        }
    }

    private final AtomicReference<Key> current;

    public AlmApiKey(AlmCredentials credentials) {
        this.current = new AtomicReference<>(new Key(credentials.apiKey(), credentials.apiSecret()));
    }

    public Key get() {
        return current.get();
    }

    public void set(Key key) {
        current.set(Objects.requireNonNull(key));
    }
}
