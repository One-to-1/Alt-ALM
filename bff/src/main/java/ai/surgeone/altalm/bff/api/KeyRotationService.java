package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.session.AlmApiKey;
import ai.surgeone.altalm.bff.alm.session.AlmAuthClient;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import ai.surgeone.altalm.bff.config.AlmProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;

/**
 * Rotating the ALM API key from the portal (P7c).
 *
 * <p>User, 2026-12-09: <em>anyone may change the key, but nobody can read the old one</em>. So there is no guard beyond
 * the one every write has ({@code RequestOriginGuard}: no cross-site request, no foreign Host), and nothing here ever
 * returns, logs or echoes a key - {@link #status()} says only where the key lives and when it last changed.
 *
 * <p>Order, chosen so a bad key can never take the server down:
 * <ol>
 *   <li><strong>Test</strong>: log in with the new key. ALM refusing it is {@link Refused}, and nothing has changed.</li>
 *   <li><strong>Write</strong> the credentials file atomically (a temp file beside it, then a move); the other keys in
 *       it - URL, domain, project - are kept as they are. The OTA sidecar reads this file on every request.</li>
 *   <li><strong>Swap</strong> the in-memory key and <strong>retire</strong> every open session - abandoned, not logged
 *       out ({@link AlmSessionPool#retireAll}) - so the next request logs in with the new key.</li>
 * </ol>
 * The test session is abandoned too: a logout would end that key's whole authentication (probe 13).
 */
@Service
public class KeyRotationService {

    private static final Logger LOG = LoggerFactory.getLogger(KeyRotationService.class);

    /** ALM did not accept the key; nothing was changed. */
    public static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    /** This server takes its key from inline properties, which the portal does not rewrite. */
    public static final class NotRotatable extends RuntimeException {
        NotRotatable(String message) {
            super(message);
        }
    }

    /** Where the key lives ({@code file} or {@code properties}) and when the file last changed - never the key. */
    public record Status(String source, String changedAt) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AlmProperties props;
    private final AlmAuthClient auth;
    private final AlmApiKey key;
    private final AlmSessionPool pool;

    public KeyRotationService(AlmProperties props, AlmAuthClient auth, AlmApiKey key, AlmSessionPool pool) {
        this.props = props;
        this.auth = auth;
        this.key = key;
        this.pool = pool;
    }

    public Status status() {
        Path file = file();
        if (file == null) {
            return new Status("properties", null);
        }
        try {
            return new Status("file", Files.getLastModifiedTime(file).toInstant().toString());
        } catch (IOException e) {
            return new Status("file", null);
        }
    }

    /**
     * Tests, writes and swaps in a new key.
     *
     * @return when it was written
     * @throws IllegalArgumentException a blank client id or secret
     * @throws Refused                  ALM did not accept the key
     * @throws NotRotatable             the key lives in properties, not a file
     * @throws IllegalStateException    ALM could not be reached to test it
     */
    public synchronized Instant rotate(String clientId, String secret) {
        AlmApiKey.Key candidate = new AlmApiKey.Key(clientId == null ? null : clientId.strip(), secret);
        Path file = file();
        if (file == null) {
            throw new NotRotatable("This server reads its ALM key from its properties, not from a credentials file, "
                    + "so it can only be changed there.");
        }
        AlmAuthClient.KeyTest test = auth.test(candidate);
        switch (test.verdict()) {
            case REFUSED -> throw new Refused("ALM did not accept this client ID and secret. Nothing was changed.");
            case FAILED -> throw new IllegalStateException(test.status() == 0
                    ? "ALM could not be reached to test the new key. Nothing was changed."
                    : "ALM answered " + test.status() + " while the new key was being tested. Nothing was changed.");
            case ACCEPTED -> {
            }
        }
        write(file, candidate);
        key.set(candidate);
        pool.retireAll();
        LOG.info("ALM API key rotated from the portal; open sessions retired");
        return Instant.now();
    }

    /** The credentials JSON with only the two key fields replaced, swapped in atomically. */
    static void write(Path file, AlmApiKey.Key k) {
        try {
            ObjectNode json = (ObjectNode) MAPPER.readTree(Files.readString(file));
            json.put("api_key", k.clientId());
            json.put("api_secret", k.secret());
            Path tmp = Files.createTempFile(file.toAbsolutePath().getParent(), ".alm-key-", ".tmp");
            try {
                Files.writeString(tmp, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(json));
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("the credentials file could not be rewritten", e);
        }
    }

    private Path file() {
        String f = props.getCredentialsFile();
        return f == null || f.isBlank() ? null : Path.of(f);
    }
}
