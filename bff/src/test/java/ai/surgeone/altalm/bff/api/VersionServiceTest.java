package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** P6 #174: a record's versions, read-only. Shapes from a VC project read on 2026-12-02; values invented. */
class VersionServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("D", "SANDBOX");
    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final VersionService service = new VersionService(entities, new AlmAccessPolicy(P, Set.of()));

    private static AlmEntityPage.AlmEntity version(String n, String date, String user, String comment) {
        return new AlmEntityPage.AlmEntity("test", Map.of("vc-version-number", List.of(n),
                "vc-checkin-date", List.of(date), "vc-checkin-time", List.of("10:00:00"),
                "vc-checkin-user-name", List.of(user), "vc-checkin-comments", List.of(comment),
                "vc-status", List.of("Checked_In")), 0, "Success", "");
    }

    @Test
    @DisplayName("newest version first, numerically (10 after 9, not before 2)")
    void newestFirst() {
        when(entities.versions(P, "tests", "57")).thenReturn(new AlmEntityPage(List.of(
                version("2", "2026-01-02", "alice", "b"), version("10", "2026-03-01", "bob", "c"),
                version("9", "2026-02-01", "carol", "a")), 3));

        List<VersionService.Version> v = service.versions(P, "tests", "57");

        assertThat(v).extracting(VersionService.Version::number).containsExactly("10", "9", "2");
        assertThat(v.getFirst()).isEqualTo(new VersionService.Version("10", "2026-03-01", "10:00:00", "bob", "c",
                "Checked_In"));
    }

    @Test
    @DisplayName("a bad id or a link collection is refused before ALM is asked")
    void refusals() {
        assertThatThrownBy(() -> service.versions(P, "tests", "5;7")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.versions(P, "defect-links", "5")).isInstanceOf(IllegalArgumentException.class);
        verify(entities, never()).versions(any(), any(), any());
    }
}
