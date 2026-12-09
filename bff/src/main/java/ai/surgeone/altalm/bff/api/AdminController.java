package ai.surgeone.altalm.bff.api;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.UncheckedIOException;
import java.util.Map;

/**
 * The ALM key Alt-ALM uses (P7c). Changing it is open to anyone on the LAN; reading it is open to no one (user,
 * 2026-12-09). Neither route ever returns a key.
 */
@RestController
@RequestMapping("/api/admin/credentials")
public class AdminController {

    /** The new key, typed into a password field. */
    public record NewKey(String clientId, String secret) {
        @Override
        public String toString() {
            return "NewKey[<redacted>]";
        }
    }

    private final KeyRotationService rotation;

    public AdminController(KeyRotationService rotation) {
        this.rotation = rotation;
    }

    @GetMapping
    public KeyRotationService.Status status() {
        return rotation.status();
    }

    @PostMapping
    public Map<String, String> rotate(@RequestBody NewKey body) {
        String at = rotation.rotate(body.clientId(), body.secret()).toString();
        return Map.of("status", "rotated", "changedAt", at);
    }

    @ExceptionHandler(KeyRotationService.Refused.class)
    public ResponseEntity<Map<String, String>> refused(KeyRotationService.Refused e) {
        return ResponseEntity.status(422).body(Map.of("error", "key-refused", "detail", e.getMessage()));
    }

    @ExceptionHandler(KeyRotationService.NotRotatable.class)
    public ResponseEntity<Map<String, String>> notRotatable(KeyRotationService.NotRotatable e) {
        return ResponseEntity.status(409).body(Map.of("error", "not-rotatable", "detail", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.status(400).body(Map.of("error", "bad-request", "detail", e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> upstream(IllegalStateException e) {
        return ResponseEntity.status(502).body(Map.of("error", "alm-unreachable", "detail", e.getMessage()));
    }

    @ExceptionHandler(UncheckedIOException.class)
    public ResponseEntity<Map<String, String>> io(UncheckedIOException e) {
        return ResponseEntity.status(500).body(Map.of("error", "write-failed",
                "detail", "The new key works, but the credentials file could not be rewritten. Nothing was changed."));
    }
}
