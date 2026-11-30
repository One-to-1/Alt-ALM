package ai.surgeone.altalm.bff.alm.metadata;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AlmMetadataCatalog#typesStrict} and {@link AlmMetadataCatalog#listsStrict} — the reads the
 * record generator (P4a S2) cannot do without.
 *
 * <p>The cases that matter are the ones where strict and lenient must <em>disagree</em> (a failure)
 * and the ones where they share state (the cache): a failure seen through the lenient path must not
 * leave anything behind that the strict path later reads as success.
 */
class AlmMetadataCatalogStrictTest {

    private static final AlmProjectRef PROJECT = new AlmProjectRef("D", "SANDBOX");
    private static final AlmProjectRef STRANGER = new AlmProjectRef("D", "NOT_ENROLLED");

    private final AlmMetadataClient client = mock(AlmMetadataClient.class);
    private final AlmMetadataCatalog catalog =
            new AlmMetadataCatalog(client, new AlmAccessPolicy(PROJECT, Set.of()));

    private static final List<AlmEntityType> REQ_TYPES = List.of(
            new AlmEntityType("1", "Folder", Optional.of(false)),
            new AlmEntityType("3", "Functional", Optional.of(true)));

    private static final Map<Integer, AlmList> LISTS = Map.of(
            1, new AlmList(1, "Y/N", List.of(new AlmList.AlmListItem("Y", "Y"))));

    // ---- typesStrict ----------------------------------------------------------------------------

    @Test
    @DisplayName("a successful read returns the subtypes")
    void typesStrictReturnsWhatWasRead() {
        when(client.fetchTypes(PROJECT, "requirement")).thenReturn(REQ_TYPES);

        assertThat(catalog.typesStrict(PROJECT, "requirement")).isEqualTo(REQ_TYPES);
    }

    @Test
    @DisplayName("a successful read of NO subtypes is an empty list, not an exception")
    void typesStrictEmptyIsAnAnswer() {
        // test, test-set and run have no subtypes on the probed project — a normal answer.
        when(client.fetchTypes(PROJECT, "test")).thenReturn(List.of());

        assertThat(catalog.typesStrict(PROJECT, "test")).isEmpty();
    }

    @Test
    @DisplayName("⚠️ a failed read THROWS, where the lenient types() returns empty")
    void typesStrictFailureThrows() {
        // defect's types endpoint answers HTTP 500 on the probed project.
        IllegalStateException upstream = new IllegalStateException("HTTP 500");
        when(client.fetchTypes(PROJECT, "defect")).thenThrow(upstream);

        assertThatThrownBy(() -> catalog.typesStrict(PROJECT, "defect"))
                .isInstanceOf(MetadataUnavailableException.class)
                .hasMessageContaining(PROJECT.pseudonym())
                .hasMessageNotContaining("SANDBOX")
                .cause().isSameAs(upstream);
        assertThat(catalog.types(PROJECT, "defect")).isEmpty();
    }

    @Test
    @DisplayName("⚠️ a failure seen first through the LENIENT path leaves no cached empty for strict")
    void lenientFailureDoesNotPoisonStrict() {
        when(client.fetchTypes(PROJECT, "requirement"))
                .thenThrow(new IllegalStateException("blip"))
                .thenReturn(REQ_TYPES);

        assertThat(catalog.types(PROJECT, "requirement")).isEmpty();   // degraded, as designed
        assertThat(catalog.typesStrict(PROJECT, "requirement")).isEqualTo(REQ_TYPES);
        verify(client, times(2)).fetchTypes(PROJECT, "requirement");
    }

    @Test
    @DisplayName("a strict failure is not cached either — the next call retries")
    void strictFailureIsNotCached() {
        when(client.fetchTypes(PROJECT, "requirement"))
                .thenThrow(new IllegalStateException("blip"))
                .thenReturn(REQ_TYPES);

        assertThatThrownBy(() -> catalog.typesStrict(PROJECT, "requirement"))
                .isInstanceOf(MetadataUnavailableException.class);
        assertThat(catalog.typesStrict(PROJECT, "requirement")).isEqualTo(REQ_TYPES);
    }

    @Test
    @DisplayName("strict and lenient share one cache: a successful read is fetched once")
    void sharesTheCache() {
        when(client.fetchTypes(PROJECT, "requirement")).thenReturn(REQ_TYPES);

        catalog.types(PROJECT, "requirement");
        catalog.typesStrict(PROJECT, "requirement");
        catalog.typesStrict(PROJECT, "requirement");

        verify(client, times(1)).fetchTypes(PROJECT, "requirement");
    }

    @Test
    @DisplayName("an access refusal is NOT converted — 'may not read' is not 'could not read'")
    void accessRefusalPassesThrough() {
        assertThatThrownBy(() -> catalog.typesStrict(STRANGER, "requirement"))
                .isInstanceOf(AlmAccessPolicy.AccessDeniedException.class);
        assertThatThrownBy(() -> catalog.listsStrict(STRANGER))
                .isInstanceOf(AlmAccessPolicy.AccessDeniedException.class);
        verify(client, never()).fetchTypes(any(), any());
        verify(client, never()).fetchLists(any());
    }

    // ---- listsStrict ----------------------------------------------------------------------------

    @Test
    @DisplayName("a successful read returns the lists, and an empty set is an answer")
    void listsStrictReturnsWhatWasRead() {
        when(client.fetchLists(PROJECT)).thenReturn(LISTS);

        assertThat(catalog.listsStrict(PROJECT)).isEqualTo(LISTS);
    }

    @Test
    @DisplayName("a successful read of NO lists is an empty map")
    void listsStrictEmptyIsAnAnswer() {
        when(client.fetchLists(PROJECT)).thenReturn(Map.of());

        assertThat(catalog.listsStrict(PROJECT)).isEmpty();
    }

    @Test
    @DisplayName("⚠️ a failed read THROWS, where the lenient lists() returns an empty map")
    void listsStrictFailureThrows() {
        when(client.fetchLists(eq(PROJECT))).thenThrow(new IllegalStateException("HTTP 503"));

        assertThatThrownBy(() -> catalog.listsStrict(PROJECT))
                .isInstanceOf(MetadataUnavailableException.class)
                .hasMessageContaining(PROJECT.pseudonym());
        assertThat(catalog.lists(PROJECT)).isEmpty();
    }

    @Test
    @DisplayName("⚠️ a lenient list failure leaves nothing behind for strict to mistake for success")
    void lenientListFailureDoesNotPoisonStrict() {
        when(client.fetchLists(PROJECT))
                .thenThrow(new IllegalStateException("blip"))
                .thenReturn(LISTS);

        assertThat(catalog.lists(PROJECT)).isEmpty();
        assertThat(catalog.listsStrict(PROJECT)).isEqualTo(LISTS);
        verify(client, times(2)).fetchLists(PROJECT);
    }
}
