package ai.surgeone.altalm.bff.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The navigation rail's honesty guarantees.
 *
 * <p>Every test here pins a claim the UI makes to a user. The rail is the one screen that talks
 * about features Alt-ALM does <em>not</em> have, so being wrong here is worse than being wrong in a
 * grid: a dead link promises something the documented API cannot deliver.
 */
class ModuleServiceTest {

    private final ModuleService service = new ModuleService();

    private List<ModuleDto.Item> items() {
        return service.rail().groups().stream().flatMap(g -> g.items().stream()).toList();
    }

    private ModuleDto.Item item(String key) {
        return items().stream().filter(i -> i.key().equals(key)).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("a READABLE entry always names a collection this build will actually serve")
    void readableEntriesAreBackedByTheAllowlist() {
        assertThat(items())
                .filteredOn(i -> i.reach() == ModuleDto.Reach.READABLE)
                // The one exemption: an Alt-ALM panel, which opens no collection (P4a S8).
                .filteredOn(i -> !ModuleService.PANELS.contains(i.key()))
                .isNotEmpty()
                .allSatisfy(i -> {
                    assertThat(i.collection()).isNotBlank();
                    // The allowlist is the security boundary the rest of the BFF enforces. An entry
                    // claiming to be readable past it would be a link that 400s.
                    assertThat(AlmCollections.isModule(i.collection())).isTrue();
                });
    }

    @Test
    @DisplayName("S8: the PANELS exemption covers only panels, and no panel key is an ALM collection")
    void panelsAreTheOnlyExemption() {
        assertThat(ModuleService.PANELS).containsExactlyInAnyOrder("generator", "analysis-view", "dashboard-view",
                "business-models", "homepage", "libraries");
        assertThat(items()).filteredOn(i -> i.reach() == ModuleDto.Reach.READABLE && i.collection().isEmpty())
                .extracting(ModuleDto.Item::key).containsExactlyInAnyOrderElementsOf(ModuleService.PANELS);
        for (String key : ModuleService.PANELS) {
            assertThat(AlmCollections.isKnown(key)).as("panel '%s' must not be a collection", key).isFalse();
            assertThat(AlmCollections.isModule(key)).isFalse();
        }
    }

    @Test
    @DisplayName("every entry that is not readable explains itself")
    void unreachableEntriesCarryTheirReason() {
        assertThat(items())
                // Empty since P7d (2026-12-09): Libraries was the last entry that was not readable.
                .filteredOn(i -> i.reach() != ModuleDto.Reach.READABLE)
                .allSatisfy(i -> assertThat(i.reason())
                        .as("entry '%s' is not readable and must say why", i.key())
                        .isNotBlank());
    }

    @Test
    @DisplayName("⚠️ 'not built yet' and 'no API reaches this' stay different answers")
    void unbuiltAndUnreachableAreDistinct() {
        // No rail entry is BUILDABLE any more: My Homepage was the last screen nobody had written, until P7b
        // (2026-12-04). Releases was the example until P3, Business Models until probe 67.
        assertThat(item("homepage").reach()).isEqualTo(ModuleDto.Reach.READABLE);
        assertThat(ModuleService.PANELS).contains("homepage");
        assertThat(item("business-models").reach()).isEqualTo(ModuleDto.Reach.READABLE);
        assertThat(item("releases").reach()).isEqualTo(ModuleDto.Reach.READABLE);

        // Libraries: every documented REST path 404s, but OTA has LibraryFactory and BaselineFactory (probe 60).
        // ⚠️ The rail said NO_API until 2026-12-03 although the feasibility matrix already scored it OTA (#147);
        // NEEDS_SIDECAR until P7d (2026-12-09), now a panel that reads them through the sidecar (probe 71).
        assertThat(item("libraries").reach()).isEqualTo(ModuleDto.Reach.READABLE);
        assertThat(ModuleService.PANELS).contains("libraries");

        // The Dashboard entries were "sidecar only" until probe 61 tried REST: both are panels now -
        // Dashboard View since probe 65 found a page's cells at dashboard-pages/{id}/items.
        assertThat(item("analysis-view").reach()).isEqualTo(ModuleDto.Reach.READABLE);
        assertThat(item("dashboard-view").reach()).isEqualTo(ModuleDto.Reach.READABLE);
        assertThat(ModuleService.PANELS).contains("dashboard-view");
    }

    @Test
    @DisplayName("probe 64: Test Resources opens the resources module - writable since RecordService fills what a "
            + "create needs")
    void testResourcesWritable() {
        assertThat(item("test-resources").reach()).isEqualTo(ModuleDto.Reach.READABLE);
        assertThat(item("test-resources").collection()).isEqualTo("resources");
        assertThat(AlmCollections.isReadOnlyModule("resources")).isFalse();
        assertThat(AlmCollections.isReadOnlyModule("defects")).isFalse();
    }

    @Test
    @DisplayName("an entry with nothing to open names no collection")
    void nonNavigableEntriesNameNoCollection() {
        assertThat(item("libraries").collection()).isEmpty();
        assertThat(item("analysis-view").collection()).isEmpty();
        assertThat(item("homepage").collection()).isEmpty();
    }

    @Test
    @DisplayName("the rail uses ALM's module names, not the collection names")
    void railUsesAlmsOwnNames() {
        // The distinction anyone who has used the stock client will notice immediately: the module
        // is Test Plan and the records in it are tests.
        assertThat(item("tests").label()).isEqualTo("Test Plan");
        assertThat(item("test-sets").label()).isEqualTo("Test Lab");
        assertThat(item("runs").label()).isEqualTo("Test Runs");
    }

    @Test
    @DisplayName("keys are unique, so the SPA can key its list on them")
    void keysAreUnique() {
        assertThat(items()).extracting(ModuleDto.Item::key).doesNotHaveDuplicates();
    }
}
