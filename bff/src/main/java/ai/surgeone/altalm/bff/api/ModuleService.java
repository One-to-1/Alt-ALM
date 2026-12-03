package ai.surgeone.altalm.bff.api;

import org.springframework.stereotype.Service;

import java.util.List;

/**
 * ALM's navigation rail, with an honest reachability verdict against each entry.
 *
 * <h2>Why the server answers this and not the SPA</h2>
 *
 * <p>The rail is a <strong>capability claim</strong>. Rendering the full stock rail as live links
 * would advertise six modules Alt-ALM cannot open, and one of them — Libraries — is not merely
 * unbuilt but unreachable over the documented API at all. Each verdict rests on probe evidence, and
 * that evidence belongs beside the code it is about; in the SPA it would be a list of assertions
 * about the API sitting where nobody would think to re-check them against the API.
 *
 * <h2>The rail's shape is a product fact, not per-project customization</h2>
 *
 * <p>Unlike the detail pane's tab strip — derived per project from {@code relations}, because a
 * project genuinely defines its own — the module rail is ALM's own product structure and is the same
 * everywhere. So it is written down here rather than discovered, and that is not a violation of
 * ADR 0005: what ADR 0005 forbids is hardcoding a project's <em>schema</em>.
 *
 * <p>What is emphatically not hardcoded is which entries work. {@link #item} refuses to let an entry
 * claim {@code READABLE} unless the collection it names is on the same allowlist the rest of the BFF
 * enforces, so the rail cannot drift into advertising a read path that was removed.
 */
@Service
public class ModuleService {

    /**
     * Rail entries that open an Alt-ALM <strong>panel</strong> rather than an ALM collection (P4a S8).
     *
     * <p>A panel is READABLE without naming a collection, which {@link #item} would otherwise
     * downgrade — so panel entries are built directly, and this set is the one, explicit exemption
     * {@code ModuleServiceTest} allows. ⚠️ A panel key must never be an ALM collection: the SPA
     * interpolates a collection into {@code /api/grid/{c}}, and {@code AlmCollections.ENTITY_OF} is a
     * security allowlist, so "generator" stays out of both.
     */
    public static final java.util.Set<String> PANELS = java.util.Set.of("generator", "analysis-view", "dashboard-view",
            "business-models");

    /** The rail, in ALM's own order and grouping. */
    public ModuleDto.Rail rail() {
        return new ModuleDto.Rail(List.of(
                new ModuleDto.Group("", List.of(
                        item("homepage", "My Homepage", "", ModuleDto.Reach.BUILDABLE,
                                "An Alt-ALM construct rather than an ALM read: there is no homepage "
                                        + "resource to fetch, so this is a page we would compose, "
                                        + "not one we can open"))),

                new ModuleDto.Group("Dashboard", List.of(
                        // A panel (see PANELS): probe 61 found the whole Analysis View tree over REST -
                        // analysis-item-folders + analysis-items - which the "OTA only" verdict never tried.
                        new ModuleDto.Item("analysis-view", "Analysis View", "", ModuleDto.Reach.READABLE, ""),
                        // A panel too: probe 65 found a page's cells at dashboard-pages/{id}/items.
                        new ModuleDto.Item("dashboard-view", "Dashboard View", "", ModuleDto.Reach.READABLE,
                                ""))),

                new ModuleDto.Group("Management", List.of(
                        item("releases", "Releases", "releases", ModuleDto.Reach.READABLE, ""),
                        item("libraries", "Libraries", "", ModuleDto.Reach.NEEDS_SIDECAR,
                                "Libraries and baselines are absent from REST (every documented path "
                                        + "404s), but OTA has LibraryFactory and BaselineFactory "
                                        + "(probe 60); no enrolled project has a library yet (probe 68), "
                                        + "so nothing renders them"))),

                new ModuleDto.Group("Requirements", List.of(
                        item("requirements", "Requirements", "requirements",
                                ModuleDto.Reach.READABLE, ""),
                        // A panel: folders over REST, models over the OTA sidecar (probe 67) - REST has
                        // no model resource at all. The old reason here conflated them with BPT components.
                        new ModuleDto.Item("business-models", "Business Models", "", ModuleDto.Reach.READABLE,
                                ""))),

                new ModuleDto.Group("Testing", List.of(
                        // Probe 64: resources + resource-folders read cleanly. Read-only in Alt-ALM (AlmCollections).
                        item("test-resources", "Test Resources", "resources", ModuleDto.Reach.READABLE, ""),
                        item("tests", "Test Plan", "tests", ModuleDto.Reach.READABLE, ""),
                        item("test-sets", "Test Lab", "test-sets", ModuleDto.Reach.READABLE, ""),
                        item("runs", "Test Runs", "runs", ModuleDto.Reach.READABLE, ""))),

                new ModuleDto.Group("Defects", List.of(
                        item("defects", "Defects", "defects", ModuleDto.Reach.READABLE, ""))),

                // Not an ALM module: Alt-ALM's own record generator (P4a). Built directly — see PANELS.
                // Whether a project may be generated into is the generator's own config answer
                // (GET /api/generator/config), never this entry's reach and never Project.writable.
                new ModuleDto.Group("Tools", List.of(
                        new ModuleDto.Item("generator", "Record Generator", "", ModuleDto.Reach.READABLE, "")))));
    }

    /**
     * Builds an entry, refusing to let it claim more reach than the allowlist actually grants.
     *
     * <p>The check runs in one direction only. An entry marked {@code READABLE} whose collection this
     * BFF will not serve is downgraded, because that pairing is a claim the app cannot honour. The
     * reverse is left alone: an entry may name a perfectly readable collection and still be
     * {@code BUILDABLE}, which just means the read works and nothing renders it.
     */
    private static ModuleDto.Item item(String key, String label, String collection,
                                       ModuleDto.Reach reach, String reason) {
        if (reach == ModuleDto.Reach.READABLE
                && (collection.isEmpty() || !AlmCollections.isModule(collection))) {
            return new ModuleDto.Item(key, label, collection, ModuleDto.Reach.BUILDABLE,
                    "Marked readable, but '" + collection + "' is not on this build's collection "
                            + "allowlist — the rail entry got ahead of the read path");
        }
        return new ModuleDto.Item(key, label, collection, reach, reason);
    }
}
