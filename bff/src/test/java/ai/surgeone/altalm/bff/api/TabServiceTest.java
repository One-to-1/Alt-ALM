package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.AlmRelation;
import ai.surgeone.altalm.bff.alm.metadata.AlmRelationParser;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The tab strip end to end over the real captured relations, with only ALM's HTTP stubbed.
 *
 * <p>Uses the probe-22 fixtures rather than hand-built relations on purpose: the parts that have
 * been wrong so far — which endpoint holds the discriminator, which column to filter — are exactly
 * the parts a hand-built relation would encode according to my current belief rather than ALM's
 * actual payload.
 */
class TabServiceTest {

    private static final AlmProjectRef PROJECT = new AlmProjectRef("D", "SANDBOX");
    private static final Path FIXTURES = Path.of("..", "tests", "fixtures");

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
    private final AlmAccessPolicy policy = new AlmAccessPolicy(PROJECT, Set.of());
    private final GridService grids = new GridService(entities, metadata, policy);
    private final TabService service = new TabService(grids, entities, metadata, policy);

    private static List<AlmRelation> relations(String entity) throws IOException {
        Path path = FIXTURES.resolve("customization-relations-" + entity + ".json");
        assumeThat(Files.exists(path)).isTrue();
        return AlmRelationParser.parseRelations(Files.readString(path));
    }

    private static FieldDescriptor field(String name) {
        return new FieldDescriptor(name, "X_" + name, AlmFieldType.STRING, name, false, true, true,
                false, false, true, true, false, 0, 255);
    }

    // ---- the link write shape -----------------------------------------------------------------
    //
    // These assert the DERIVED create body against the hand-written bodies in api-ref 6.2/6.3/6.5,
    // which were verified by probe 4 and re-verified live by probe 38. That agreement is the whole
    // argument for deriving the shape instead of hardcoding it per entity: if the derivation ever
    // drifts, it drifts away from a body ALM is known to accept.

    private static TabDto.Table tableOf(TabDto.Strip strip, String collection, String scopeField) {
        return strip.tabs().stream()
                .filter(t -> t.collection().equals(collection))
                .flatMap(t -> t.tables().stream())
                .filter(t -> t.link() != null && t.link().ownerField().equals(scopeField))
                .findFirst().orElseThrow();
    }

    @Test
    @DisplayName("a coverage link is written as requirement-id + test-id + entity-type (api-ref 6.2)")
    void coverageLinkShapeMatchesTheVerifiedBody() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));

        TabDto.Link link = tableOf(service.strip(PROJECT, "requirements"),
                "requirement-coverages", "requirement-id").link();

        assertThat(link.collection()).isEqualTo("requirement-coverages");
        assertThat(link.targetField()).isEqualTo("test-id");
        assertThat(link.fixed()).containsExactly(entry("entity-type", "test"));
    }

    @Test
    @DisplayName("⚠️ a defect link written from a REQUIREMENT puts the requirement at the SECOND endpoint")
    void defectLinkFromARequirementUsesTheSecondEndpoint() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));

        TabDto.Link link = tableOf(service.strip(PROJECT, "requirements"),
                "defect-links", "second-endpoint-id").link();

        // The discriminator describes the OPEN record here, not the far end — the opposite of the
        // defect-side case below. Treating "first" and "second" as fixed positions would produce a
        // body that is right in one direction and silently wrong in the other; probe 38 created
        // rows through both, so this is behaviour rather than inference.
        assertThat(link.targetField()).isEqualTo("first-endpoint-id");
        assertThat(link.fixed()).containsExactly(entry("second-endpoint-type", "requirement"));
    }

    @Test
    @DisplayName("⚠️ …and written from a DEFECT it is the far end the discriminator describes")
    void defectLinkFromADefectDescribesTheFarEnd() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("defect"))).thenReturn(relations("defect"));

        List<TabDto.Link> fromDefect = service.strip(PROJECT, "defects").tabs().stream()
                .filter(t -> t.collection().equals("defect-links"))
                .flatMap(t -> t.tables().stream())
                .map(TabDto.Table::link)
                .filter(java.util.Objects::nonNull)
                .filter(l -> l.ownerField().equals("first-endpoint-id"))
                .toList();

        assertThat(fromDefect).isNotEmpty();
        assertThat(fromDefect).allSatisfy(l -> {
            assertThat(l.targetField()).isEqualTo("second-endpoint-id");
            assertThat(l.fixed()).containsKey("second-endpoint-type");
        });
        // One table per far-end kind, because defect-link is one table serving seven entity types
        // (probe 23). Probe 38 created rows for test, test-set and test-config, narrowing api-ref
        // 6.5's UNVERIFIED note; run, run-step and test-instance stay unverified only because the
        // sandbox has none to point at.
        assertThat(fromDefect).extracting(l -> l.fixed().get("second-endpoint-type"))
                .contains("requirement", "test", "test-set");
    }

    @Test
    @DisplayName("traceability offers both directions, and they write opposite columns")
    void traceabilityWritesBothDirections() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));

        List<TabDto.Link> traces = service.strip(PROJECT, "requirements").tabs().stream()
                .filter(t -> t.collection().equals("req-traces"))
                .flatMap(t -> t.tables().stream())
                .map(TabDto.Table::link)
                .filter(java.util.Objects::nonNull)
                .toList();

        // ALM's Requirement Traceability tab holds two grids, and they are not cosmetic: linking
        // from "Trace To" and from "Trace From" write from-req-id and to-req-id the other way
        // round. A single link action defaulting to one of them would file half the links backwards.
        assertThat(traces).hasSize(2);
        assertThat(traces).extracting(TabDto.Link::ownerField)
                .containsExactlyInAnyOrder("from-req-id", "to-req-id");
        assertThat(traces).allSatisfy(l -> assertThat(l.fixed()).isEmpty());
    }

    @Test
    @DisplayName("⚠️ tables that are not links carry no link shape, including ones that look like links")
    void nonLinkTablesOfferNothing() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("test"))).thenReturn(relations("test"));

        TabDto.Strip strip = service.strip(PROJECT, "tests");

        // A test set's instances and a test's runs are reached by an id and carry a far-end id, so
        // the same derivation would happily describe "link a test into this set". That operation is
        // real but it is CREATING A TEST INSTANCE — Test Lab's job, needing fields no relation
        // names — and offering it here would be inventing a create shape.
        assertThat(strip.tabs()).filteredOn(t -> !t.collection().equals("requirement-coverages")
                        && !t.collection().equals("defect-links"))
                .flatExtracting(TabDto.Tab::tables)
                .allSatisfy(t -> assertThat(t.link()).isNull());

        // And attachments, which are files rather than links between records.
        assertThat(strip.tabs()).filteredOn(TabDto.Tab::attachment)
                .flatExtracting(TabDto.Tab::tables)
                .allSatisfy(t -> assertThat(t.link()).isNull());
    }

    @Test
    @DisplayName("the strip is derived from relations, and names the collection behind each tab")
    void stripComesFromRelations() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));

        TabDto.Strip strip = service.strip(PROJECT, "requirements");

        assertThat(strip.tabs()).extracting(TabDto.Tab::collection)
                .contains("attachments", "defect-links", "req-traces", "requirement-coverages");
        assertThat(strip.tabs()).filteredOn(TabDto.Tab::attachment).hasSize(1);
    }

    @Test
    @DisplayName("a test has a Parameters tab, from its composition relation, filtered by parent-id")
    void testHasAParametersTab() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("test"))).thenReturn(relations("test"));

        TabDto.Tab params = service.strip(PROJECT, "tests").tabs().stream()
                .filter(t -> t.collection().equals("test-parameters"))
                .findFirst().orElseThrow();

        // testToParameterComposition: the reference lives in the parameter, as parent-id. Probe 41
        // read the flat collection that way and got exactly the nested route's rows.
        assertThat(params.relations()).contains("testToParameterComposition");
        assertThat(params.tables()).singleElement().satisfies(t -> {
            assertThat(t.scopeField()).isEqualTo("parent-id");
            // Not a link: a parameter is created by its own route, not by pointing at a record.
            assertThat(t.link()).isNull();
        });
    }

    @Test
    @DisplayName("each table carries the filter that would scope a drill-in to the open record")
    void tableCarriesItsScopeFilter() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));

        TabDto.Strip strip = service.strip(PROJECT, "requirements");
        List<TabDto.Table> tables = strip.tabs().stream().flatMap(t -> t.tables().stream()).toList();

        // The scope is the SAME column the tab's own query uses. If these two ever diverge, a
        // drill-in shows a different set of rows than the tab it was opened from — the kind of bug
        // that reads as a data problem rather than as a wiring one.
        assertThat(tables).isNotEmpty();
        assertThat(tables).filteredOn(TabDto.Table::scopable).isNotEmpty()
                .allSatisfy(t -> assertThat(t.scopeField()).isNotBlank());

        // Keyed off the TAB's collection, not the table's targetEntity: targetEntity names the far
        // end a row navigates to (a test), while the scope filters the join rows themselves.
        TabDto.Table coverage = strip.tabs().stream()
                .filter(t -> t.collection().equals("requirement-coverages"))
                .flatMap(t -> t.tables().stream())
                .findFirst().orElseThrow();
        assertThat(coverage.scopeField()).isEqualTo("requirement-id");
    }

    @Test
    @DisplayName("⚠️ a polymorphic table's scope carries the discriminator, not just the id")
    void polymorphicTableScopeKeepsTheTypeClause() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));

        TabDto.Strip strip = service.strip(PROJECT, "requirements");
        TabDto.Table links = strip.tabs().stream()
                .filter(t -> t.collection().equals("defect-links"))
                .flatMap(t -> t.tables().stream())
                .findFirst().orElseThrow();

        // Same reason the tab itself filters on type (probe 23): defect-link serves seven entity
        // types from one table, so an id-only drill-in would list other entities' links under this
        // requirement's heading.
        assertThat(links.scopeFixed()).isNotEmpty();
    }

    @Test
    @DisplayName("⚠️ scopability is about the rows' own collection, not the far end they link to")
    void scopabilityIgnoresTheFarEnd() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));

        TabDto.Strip strip = service.strip(PROJECT, "requirements");
        TabDto.Tab coverage = strip.tabs().stream()
                .filter(t -> t.collection().equals("requirement-coverages"))
                .findFirst().orElseThrow();
        TabDto.Table table = coverage.tables().getFirst();

        // The trap this pins: targetCollection is `tests` — what a coverage row LINKS TO — while a
        // drill-in must open `requirement-coverages`, the rows themselves. Gating scopability on
        // targetCollection would open the wrong module carrying a filter that does not apply to it,
        // and `tests` filtered by `requirement-id` is a 404, not an empty grid.
        assertThat(table.targetCollection()).isNotEqualTo(coverage.collection());
        assertThat(table.scopable()).isTrue();
        assertThat(table.scopeField()).isEqualTo("requirement-id");
    }

    @Test
    @DisplayName("⚠️ Business Models Linkage is dropped, with the reason, because bpm-links 404s")
    void unreadableTabIsDroppedWithAReason() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));

        TabDto.Strip strip = service.strip(PROJECT, "requirements");

        // ALM shows this tab; we cannot fill it, because the obvious collection name is a 404
        // (probe 23) and guessing another would produce a tab that fails on click. The drop reason
        // ships to the client so the absence is explainable without re-running a probe.
        assertThat(strip.tabs()).extracting(TabDto.Tab::label)
                .doesNotContain("Business Models Linkage");
        assertThat(strip.dropped().values()).anyMatch(reason -> reason.contains("bpm-link"));
    }

    @Test
    @DisplayName("a tab's query is built from the relation's storage descriptor, not a special case")
    void tabRowsFilterByTheRelationsOwnColumn() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));
        when(metadata.fields(eq(PROJECT), eq("req-trace")))
                .thenReturn(List.of(field("id"), field("from-req-id"), field("to-req-id")));
        AtomicReference<AlmQuery> sent = captureQuery();

        service.rows(PROJECT, "requirements", "605", "req-trace");

        // req-trace's own columns drive the filter — nothing here is hardcoded per entity. Both
        // directions are queried, one table each; the captured query is whichever ran last.
        assertThat(sent.get().toQueryString()).containsAnyOf("from-req-id", "to-req-id");
        assertThat(sent.get().toQueryString()).contains("605");
    }

    @Test
    @DisplayName("⚠️ a polymorphic tab filters on the type too, or it lists other entities' links")
    void polymorphicTabAddsTheDiscriminator() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));
        when(metadata.fields(eq(PROJECT), eq("defect-link")))
                .thenReturn(List.of(field("id"), field("second-endpoint-id"),
                        field("second-endpoint-type")));
        AtomicReference<AlmQuery> sent = captureQuery();

        service.rows(PROJECT, "requirements", "605", "defect-link");

        // One defect-links table serves seven entity types (probe 23). Without the second clause a
        // requirement numbered 605 would show the linked defects of a test numbered 605.
        String query = sent.get().toQueryString();
        assertThat(query).contains("second-endpoint-id", "605");
        assertThat(query).contains("second-endpoint-type", "requirement");
    }

    @Test
    @DisplayName("an unknown tab key is absent, not an error — the strip is per-project")
    void unknownTabKeyIsEmpty() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));

        assertThat(service.rows(PROJECT, "requirements", "605", "no-such-tab")).isEmpty();
    }

    @Test
    @DisplayName("a relation naming a field the related entity does not have fails loudly")
    void relationEntityDisagreementIsNotQueried() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));
        // The relation says filter req-trace by from-req-id; this project's req-trace has no such
        // field. Querying anyway returns an opaque 404 that looks like a malformed query (probe 17).
        when(metadata.fields(eq(PROJECT), eq("req-trace"))).thenReturn(List.of(field("id")));

        assertThatThrownBy(() -> service.rows(PROJECT, "requirements", "605", "req-trace"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("from-req-id")
                .hasMessageContaining("disagree");
    }

    @Test
    @DisplayName("a refused project is refused before any metadata is read")
    void accessIsCheckedFirst() {
        AlmProjectRef stranger = new AlmProjectRef("D", "NOT_ALLOWED");

        assertThatThrownBy(() -> service.strip(stranger, "requirements"))
                .isInstanceOf(AlmAccessPolicy.AccessDeniedException.class);
    }

    /** Captures the query the grid would send, and returns an empty page so the read completes. */
    private AtomicReference<AlmQuery> captureQuery() {
        AtomicReference<AlmQuery> sent = new AtomicReference<>();
        when(entities.page(any(), any(), any())).thenAnswer(inv -> {
            sent.set(inv.getArgument(2));
            return new AlmEntityPage(List.of(), 0);
        });
        return sent;
    }

    @Test
    @DisplayName("⚠️ a row's Name comes from the FAR record, not from the join row's own name column")
    void farEndNameIsResolvedSeparately() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));
        when(metadata.fields(eq(PROJECT), eq("req-trace")))
                .thenReturn(List.of(field("id"), field("from-req-id"), field("to-req-id")));

        when(entities.page(any(), any(), any())).thenAnswer(inv -> {
            String collection = inv.getArgument(1);
            if ("requirements".equals(collection)) {
                // The far-end lookup.
                return new AlmEntityPage(List.of(new AlmEntityPage.AlmEntity("requirement",
                        Map.of("id", List.of("900"), "name", List.of("Far requirement")),
                        0, "Success", "")), 1);
            }
            return new AlmEntityPage(List.of(new AlmEntityPage.AlmEntity("req-trace",
                    Map.of("id", List.of("7"), "from-req-id", List.of("605"),
                            "to-req-id", List.of("900")),
                    0, "Success", "")), 1);
        });

        List<TabDto.TableRows> tables =
                service.rows(PROJECT, "requirements", "605", "req-trace").orElseThrow();

        // ALM's Traceability grid leads with "Req: Name", and that name is NOT on the trace row —
        // `req-trace` has no name column at all. Resolving it is the only way the column exists;
        // taking a name off the join row is what would have shown the wrong record.
        TabDto.LinkTarget target = tables.stream()
                .flatMap(t -> t.targets().values().stream())
                .filter(t -> "900".equals(t.id()))
                .findFirst().orElseThrow();
        assertThat(target.name()).isEqualTo("Far requirement");
    }

    @Test
    @DisplayName("a far-end lookup that fails leaves the name blank, not the tab broken")
    void nameLookupFailureIsNotFatal() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));
        when(metadata.fields(eq(PROJECT), eq("req-trace")))
                .thenReturn(List.of(field("id"), field("from-req-id"), field("to-req-id")));
        when(entities.page(any(), any(), any())).thenAnswer(inv -> {
            if ("requirements".equals(inv.<String>getArgument(1))) {
                throw new IllegalStateException("far-end lookup exploded");
            }
            return new AlmEntityPage(List.of(new AlmEntityPage.AlmEntity("req-trace",
                    Map.of("id", List.of("7"), "to-req-id", List.of("900")), 0, "Success", "")), 1);
        });

        List<TabDto.TableRows> tables =
                service.rows(PROJECT, "requirements", "605", "req-trace").orElseThrow();

        // The rows and their links survive; only the cosmetic column is lost.
        assertThat(tables).isNotEmpty();
        assertThat(tables.stream().flatMap(t -> t.targets().values().stream()))
                .allSatisfy(t -> assertThat(t.name()).isEmpty());
    }

    @Test
    @DisplayName("the populated map marks a tab that holds rows, and one that does not")
    void populatedMarksTabsWithRows() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));
        when(metadata.fields(eq(PROJECT), any())).thenReturn(List.of(
                field("id"), field("from-req-id"), field("to-req-id"), field("parent-id"),
                field("parent-type"), field("second-endpoint-id"), field("second-endpoint-type"),
                field("requirement-id"), field("entity-type")));
        // req-traces has rows; nothing else does.
        when(entities.page(any(), any(), any())).thenAnswer(inv -> {
            String collection = inv.getArgument(1);
            return "req-traces".equals(collection)
                    ? new AlmEntityPage(List.of(new AlmEntityPage.AlmEntity("req-trace",
                            Map.of("id", List.of("7")), 0, "Success", "")), 1)
                    : new AlmEntityPage(List.of(), 0);
        });

        Map<String, Boolean> populated = service.populated(PROJECT, "requirements", "605");

        assertThat(populated).containsEntry("req-trace", true);
        assertThat(populated).containsEntry("attachment", false);
    }

    @Test
    @DisplayName("⚠️ a tab whose probe fails is ABSENT from the map, never reported empty")
    void aFailedProbeIsUnknownNotEmpty() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));
        // No fields stubbed for req-trace, so filtersFor throws for that tab only.
        when(metadata.fields(eq(PROJECT), any())).thenReturn(List.of(
                field("id"), field("parent-id"), field("parent-type"),
                field("second-endpoint-id"), field("second-endpoint-type"),
                field("requirement-id"), field("entity-type")));
        when(entities.page(any(), any(), any())).thenReturn(new AlmEntityPage(List.of(), 0));

        Map<String, Boolean> populated = service.populated(PROJECT, "requirements", "605");

        // "Empty" and "we could not tell" look identical to a user, and only one of them is a claim
        // we can make. The tab simply goes unmarked.
        assertThat(populated).doesNotContainKey("req-trace");
        assertThat(populated).containsEntry("attachment", false);
    }

    @Test
    @DisplayName("tab rows come back shaped as a grid, so the SPA reuses its table")
    void tabRowsAreAGrid() throws IOException {
        when(metadata.relations(eq(PROJECT), eq("requirement"))).thenReturn(relations("requirement"));
        when(metadata.fields(eq(PROJECT), eq("req-trace")))
                .thenReturn(List.of(field("id"), field("from-req-id"), field("to-req-id")));
        when(entities.page(any(), any(), any())).thenReturn(new AlmEntityPage(
                List.of(new AlmEntityPage.AlmEntity("req-trace",
                        Map.of("id", List.of("7")), 0, "Success", "")), 1));

        List<TabDto.TableRows> tables =
                service.rows(PROJECT, "requirements", "605", "req-trace").orElseThrow();

        assertThat(tables).isNotEmpty();
        assertThat(tables.getFirst().grid().collection()).isEqualTo("req-traces");
        assertThat(tables.getFirst().grid().rows()).singleElement()
                .satisfies(r -> assertThat(r.id()).isEqualTo("7"));
    }
}
