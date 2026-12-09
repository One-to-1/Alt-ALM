package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.session.AlmApiKey;
import ai.surgeone.altalm.bff.alm.session.AlmAuthClient;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.session.AlmSessionPool;
import ai.surgeone.altalm.bff.config.AlmProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** P7c: rotating the ALM key from the portal - tested first, written atomically, never readable. Invented values. */
class KeyRotationServiceTest {

    @TempDir
    Path dir;

    private final AlmAuthClient auth = mock(AlmAuthClient.class);
    private final AlmSessionPool pool = mock(AlmSessionPool.class);
    private final AlmApiKey key =
            new AlmApiKey(new AlmCredentials("https://alm.invalid/qcbin", "old-id", "old-secret", "D", "P"));

    private static AlmAuthClient.KeyTest verdict(AlmAuthClient.KeyTest.Verdict v, int status) {
        return new AlmAuthClient.KeyTest(v, status);
    }

    private KeyRotationService service(Path file) {
        AlmProperties props = new AlmProperties();
        props.setCredentialsFile(file == null ? null : file.toString());
        return new KeyRotationService(props, auth, key, pool);
    }

    private Path credentials() throws Exception {
        Path f = dir.resolve("ALM_API_credentials.json");
        Files.writeString(f, "{\"alm_adress\":\"https://alm.invalid\",\"api_key\":\"old-id\",\"api_secret\":\"old-secret\","
                + "\"domain\":\"D\",\"project\":\"P\"}");
        return f;
    }

    @Test
    @DisplayName("a key ALM accepts is written in place of the old one, the rest of the file kept; sessions retired")
    void rotates() throws Exception {
        Path f = credentials();
        when(auth.test(any(AlmApiKey.Key.class))).thenReturn(verdict(AlmAuthClient.KeyTest.Verdict.ACCEPTED, 200));
        service(f).rotate("  new-id ", "new-secret");

        JsonNode json = new ObjectMapper().readTree(Files.readString(f));
        assertThat(json.path("api_key").asString()).isEqualTo("new-id");
        assertThat(json.path("api_secret").asString()).isEqualTo("new-secret");
        assertThat(json.path("alm_adress").asString()).isEqualTo("https://alm.invalid");
        assertThat(json.path("domain").asString()).isEqualTo("D");
        assertThat(key.get()).isEqualTo(new AlmApiKey.Key("new-id", "new-secret"));
        verify(pool).retireAll();
        try (var files = Files.list(dir)) {
            assertThat(files).containsExactly(f); // no temp file left behind
        }
    }

    @Test
    @DisplayName("a key ALM refuses changes nothing: not the file, not the key, not the sessions")
    void refused() throws Exception {
        Path f = credentials();
        String before = Files.readString(f);
        when(auth.test(any(AlmApiKey.Key.class))).thenReturn(verdict(AlmAuthClient.KeyTest.Verdict.REFUSED, 401));

        assertThatThrownBy(() -> service(f).rotate("bad", "bad")).isInstanceOf(KeyRotationService.Refused.class);
        assertThat(Files.readString(f)).isEqualTo(before);
        assertThat(key.get().clientId()).isEqualTo("old-id");
        verify(pool, never()).retireAll();
    }

    @Test
    @DisplayName("ALM down while testing is not a refusal - and still changes nothing")
    void upstreamDown() throws Exception {
        Path f = credentials();
        when(auth.test(any(AlmApiKey.Key.class)))
                .thenReturn(verdict(AlmAuthClient.KeyTest.Verdict.FAILED, 502))
                .thenReturn(verdict(AlmAuthClient.KeyTest.Verdict.FAILED, 0));

        assertThatThrownBy(() -> service(f).rotate("id", "s")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("502");
        assertThatThrownBy(() -> service(f).rotate("id", "s")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("could not be reached");
        assertThat(key.get().clientId()).isEqualTo("old-id");
    }

    @Test
    @DisplayName("blank input is refused before ALM is asked; a key held in properties cannot be rotated here")
    void refusedBeforeAsking() throws Exception {
        assertThatThrownBy(() -> service(credentials()).rotate(" ", "s")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service(null).rotate("id", "s")).isInstanceOf(KeyRotationService.NotRotatable.class);
        verify(auth, never()).test(any(AlmApiKey.Key.class));
        assertThat(service(null).status()).isEqualTo(new KeyRotationService.Status("properties", null));
    }

    @Test
    @DisplayName("status says where the key lives and when it changed - never the key")
    void statusNeverShowsTheKey() throws Exception {
        KeyRotationService.Status s = service(credentials()).status();
        assertThat(s.source()).isEqualTo("file");
        assertThat(s.changedAt()).isNotNull();
        assertThat(s.toString()).doesNotContain("old-id").doesNotContain("old-secret");
        assertThat(new AlmApiKey.Key("id", "secret").toString()).doesNotContain("secret]").doesNotContain("=id");
    }
}
