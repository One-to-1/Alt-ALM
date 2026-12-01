package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.AlmRelationParser;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What {@link LinkService} sends, and what it refuses to send.
 *
 * <p>The strip is stubbed rather than derived here on purpose — {@code TabServiceTest} already pins
 * the derivation against the real relation fixtures, and repeating that would test the same thing
 * twice while making these cases unreadable. What is left for this class is the half a derivation
 * test cannot see: that the shape is turned into the right body, and that the identity handed to
 * verification actually selects the row.
 */
class LinkServiceTest {

    private static final AlmProjectRef PROJECT = new AlmProjectRef("D", "SANDBOX");

    private final TabService tabs = mock(TabService.class);
    private final RecordService records = mock(RecordService.class);
    private final LinkService service = new LinkService(tabs, records);

    /** The coverage shape as it comes off the real requirement relations (api-ref 6.2). */
    private void stripOffering(TabDto.Link link) {
        stripOffering(link, "tests");
    }

    /** A strip whose one table points at {@code targetCollection}. */
    private void stripOffering(TabDto.Link link, String targetCollection) {
        TabDto.Table table = new TabDto.Table("tbl", "Test Coverage", "test", targetCollection, true,
                "requirement-id", Map.of(), link);
        TabDto.Tab tab = new TabDto.Tab("cov", "Test Coverage", "requirement-coverages", false,
                List.of(table), List.of());
        when(tabs.strip(eq(PROJECT), anyString()))
                .thenReturn(new TabDto.Strip("requirements", List.of(tab), Map.of()));
    }

    private static TabDto.Link coverage() {
        return new TabDto.Link("requirement-coverages", "requirement-id", "test-id",
                Map.of("entity-type", "test"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, List<String>> fieldsSent() {
        ArgumentCaptor<Map<String, List<String>>> captor = ArgumentCaptor.forClass(Map.class);
        verify(records).create(eq(PROJECT), eq("requirement-coverages"), captor.capture(), any());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> identitySent() {
        ArgumentCaptor<Map<String, String>> captor = ArgumentCaptor.forClass(Map.class);
        verify(records).create(eq(PROJECT), eq("requirement-coverages"), any(), captor.capture());
        return captor.getValue();
    }

    @Nested
    @DisplayName("the body")
    class Body {

        @Test
        @DisplayName("carries both endpoints and the discriminator, and nothing else")
        void sendsTheDerivedShape() {
            stripOffering(coverage());

            service.link(PROJECT, "requirements", "217", "cov", "tbl", "21");

            assertThat(fieldsSent()).containsOnly(
                    entry("requirement-id", List.of("217")),
                    entry("test-id", List.of("21")),
                    entry("entity-type", List.of("test")));
        }

        @Test
        @DisplayName("⚠️ the identity is the whole shape, so a 5xx create can still be resolved")
        void identitySelectsExactlyThisRow() {
            stripOffering(coverage());

            service.link(PROJECT, "requirements", "217", "cov", "tbl", "21");

            // Not a nicety. Probe 38 sent this exact body and got HTTP 500 back — and the row
            // committed. Without an identity a link create has no name to verify by, so every such
            // write would be served as 502 "we cannot tell", for the one write in this app whose
            // row is completely described by what was sent.
            assertThat(identitySent()).containsOnly(
                    entry("requirement-id", "217"),
                    entry("test-id", "21"),
                    entry("entity-type", "test"));
        }

        @Test
        @DisplayName("writes into the link collection, not the collection the caller named")
        void writesIntoTheLinkCollection() {
            stripOffering(coverage());

            service.link(PROJECT, "requirements", "217", "cov", "tbl", "21");

            // The route says `requirements`; the row goes into `requirement-coverages`. A caller
            // never names the collection a link lands in — that is what stops this endpoint being a
            // way to write anywhere the session can reach.
            verify(records).create(eq(PROJECT), eq("requirement-coverages"), any(), any());
        }
    }

    @Nested
    @DisplayName("what it refuses")
    class Refusals {

        @Test
        @DisplayName("a table with no link shape, naming it as a decision rather than a 404")
        void refusesATableThatTakesNoLinks() {
            stripOffering(null);

            assertThatThrownBy(() -> service.link(PROJECT, "tests", "21", "cov", "tbl", "9"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("does not take new links");
            verify(records, never()).create(any(), anyString(), any(), any());
        }

        @Test
        @DisplayName("an unknown tab and an unknown table, with different messages")
        void refusesUnknownKeys() {
            stripOffering(coverage());

            assertThatThrownBy(() -> service.link(PROJECT, "requirements", "217", "nope", "tbl", "21"))
                    .hasMessageContaining("no tab 'nope'");
            assertThatThrownBy(() -> service.link(PROJECT, "requirements", "217", "cov", "nope", "21"))
                    .hasMessageContaining("no table 'nope'");
        }

        @Test
        @DisplayName("⚠️ a target that is not a record id — because the same value is used to VERIFY")
        void refusesANonNumericTarget() {
            stripOffering(coverage());

            // AlmQuery refuses ALM's own grammar characters rather than inventing an escaping
            // scheme, so a target carrying one would make the identity query unanswerable and turn
            // a knowable outcome back into UNKNOWN. Refusing here says which value was wrong.
            assertThatThrownBy(() -> service.link(PROJECT, "requirements", "217", "cov", "tbl", "21;x"))
                    .hasMessageContaining("must be a record id");
            verify(records, never()).create(any(), anyString(), any(), any());
        }

        @Test
        @DisplayName("linking a record to itself — both ends in the same collection")
        void refusesASelfLink() {
            stripOffering(new TabDto.Link("req-traces", "from-req-id", "to-req-id", Map.of()),
                    "requirements");

            assertThatThrownBy(() -> service.link(PROJECT, "requirements", "217", "cov", "tbl", "217"))
                    .hasMessageContaining("cannot be linked to itself");
            verify(records, never()).create(any(), anyString(), any(), any());
        }

        @Test
        @DisplayName("⚠️ equal ids in DIFFERENT collections are different records, and link normally")
        void equalIdsAcrossCollectionsAreNotASelfLink() {
            stripOffering(coverage());

            // Requirement 217 and test 217: ids are per-table sequences. This used to be refused as
            // a self-link — found in P4a S3, where generated requirements and tests collide on ids.
            service.link(PROJECT, "requirements", "217", "cov", "tbl", "217");

            assertThat(fieldsSent()).containsOnly(
                    entry("requirement-id", List.of("217")),
                    entry("test-id", List.of("217")),
                    entry("entity-type", List.of("test")));
        }

        @Test
        @DisplayName("a missing target, before it reaches the strip")
        void refusesAMissingTarget() {
            assertThatThrownBy(() -> service.link(PROJECT, "requirements", "217", "cov", "tbl", null))
                    .hasMessageContaining("targetId is required");
            assertThatThrownBy(() -> service.link(PROJECT, "requirements", "", "cov", "tbl", "21"))
                    .hasMessageContaining("id is required");
        }
    }

    /**
     * {@link LinkService#linkWith} — the generator's entry point, which must send byte-for-byte what
     * {@link LinkService#link} sends, because {@code link} is now a lookup plus this.
     */
    @Nested
    @DisplayName("linkWith, given a shape")
    class LinkWith {

        @Test
        @DisplayName("sends the same body and identity link() sends, without reading the strip")
        void sameBodyAsLink() {
            service.linkWith(PROJECT, coverage(), "217", "21");

            assertThat(fieldsSent()).containsOnly(
                    entry("requirement-id", List.of("217")),
                    entry("test-id", List.of("21")),
                    entry("entity-type", List.of("test")));
            assertThat(identitySent()).containsOnly(
                    entry("requirement-id", "217"),
                    entry("test-id", "21"),
                    entry("entity-type", "test"));
            verify(tabs, never()).strip(any(), anyString());
        }

        @Test
        @DisplayName("keeps every refusal link() has: non-numeric target, self-link, missing ends")
        void sameRefusals() {
            assertThatThrownBy(() -> service.linkWith(PROJECT, coverage(), "217", "21;x"))
                    .hasMessageContaining("must be a record id");
            assertThatThrownBy(() -> service.linkWith(PROJECT, coverage(), "217", "217"))
                    .hasMessageContaining("cannot be linked to itself");
            assertThatThrownBy(() -> service.linkWith(PROJECT, coverage(), "", "21"))
                    .hasMessageContaining("id is required");
            assertThatThrownBy(() -> service.linkWith(PROJECT, coverage(), "217", null))
                    .hasMessageContaining("targetId is required");
            assertThatThrownBy(() -> service.linkWith(PROJECT, null, "217", "21"))
                    .hasMessageContaining("shape is required");
            assertThatThrownBy(() -> service.linkWith(PROJECT, coverage(), "217", "217", true))
                    .hasMessageContaining("cannot be linked to itself");
            verify(records, never()).create(any(), anyString(), any(), any());
        }

        @Test
        @DisplayName("told the ends are different collections, equal ids are linked")
        void crossCollectionEqualIds() {
            service.linkWith(PROJECT, coverage(), "217", "217", false);

            assertThat(identitySent()).containsOnly(
                    entry("requirement-id", "217"),
                    entry("test-id", "217"),
                    entry("entity-type", "test"));
        }

        @Test
        @DisplayName("⚠️ a hand-built shape naming a non-link collection is refused")
        void refusesANonLinkCollection() {
            // linkWith takes a shape rather than reading the strip, so it re-checks the one
            // property that keeps the link path from becoming a general create: the allowlist.
            TabDto.Link forged = new TabDto.Link("tests", "parent-id", "id", Map.of());

            assertThatThrownBy(() -> service.linkWith(PROJECT, forged, "217", "21"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("not a link collection");
            verify(records, never()).create(any(), anyString(), any(), any());
        }
    }

    /**
     * {@link LinkService#shapeFor} over the <em>real</em> captured relations, with a real
     * {@link TabService} — unlike the cases above, which stub the strip.
     *
     * <p>The difference is the point. What {@code shapeFor} adds is a selection over the strip, and
     * the case it exists to get right — two traceability tables into the same collection, towards
     * the same module — is a property of ALM's payload. A stubbed strip would contain however many
     * tables this test's author believed in.
     */
    @Nested
    @DisplayName("shapeFor, over the real requirement relations")
    class ShapeFor {

        private final AlmEntityClient entities = mock(AlmEntityClient.class);
        private final AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
        private final AlmAccessPolicy policy = new AlmAccessPolicy(PROJECT, Set.of());
        private final TabService realTabs = new TabService(
                new GridService(entities, metadata, policy), entities, metadata, policy);
        private final LinkService real = new LinkService(realTabs, records);

        private void requirementRelations() throws IOException {
            Path path = Path.of("..", "tests", "fixtures", "customization-relations-requirement.json");
            assumeThat(Files.exists(path)).isTrue();
            when(metadata.relations(eq(PROJECT), eq("requirement")))
                    .thenReturn(AlmRelationParser.parseRelations(Files.readString(path)));
        }

        @Test
        @DisplayName("requirement → coverage → test is unique: requirement-id, test-id, entity-type=test")
        void coverageIsUnique() throws IOException {
            requirementRelations();

            TabDto.Link link = real.shapeFor(PROJECT, "requirements", "requirement-coverages",
                    "tests", null);

            // The same body api-ref 6.2 hand-wrote and probe 38 re-verified live.
            assertThat(link.collection()).isEqualTo("requirement-coverages");
            assertThat(link.ownerField()).isEqualTo("requirement-id");
            assertThat(link.targetField()).isEqualTo("test-id");
            assertThat(link.fixed()).containsExactly(entry("entity-type", "test"));
        }

        @Test
        @DisplayName("⚠️ req-traces is ambiguous without an owner field — two directions, refused")
        void traceWithoutOwnerFieldIsRefused() throws IOException {
            requirementRelations();

            assertThatThrownBy(() -> real.shapeFor(PROJECT, "requirements", "req-traces",
                    "requirements", null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("found 2");
        }

        @Test
        @DisplayName("req-traces with owner from-req-id resolves to the one table writing to-req-id")
        void traceWithOwnerFieldResolves() throws IOException {
            requirementRelations();

            TabDto.Link link = real.shapeFor(PROJECT, "requirements", "req-traces",
                    "requirements", "from-req-id");

            assertThat(link.collection()).isEqualTo("req-traces");
            assertThat(link.ownerField()).isEqualTo("from-req-id");
            assertThat(link.targetField()).isEqualTo("to-req-id");
            assertThat(link.fixed()).isEmpty();
        }

        @Test
        @DisplayName("S7: from a DEFECT with owner first-endpoint-id, one shape per far end the generator links")
        void defectShapesForTheGenerator() throws IOException {
            Path path = Path.of("..", "tests", "fixtures", "customization-relations-defect.json");
            assumeThat(Files.exists(path)).isTrue();
            when(metadata.relations(eq(PROJECT), eq("defect")))
                    .thenReturn(AlmRelationParser.parseRelations(Files.readString(path)));

            // Exactly what ProjectContextLoader asks, and what project-context-sandbox.json records.
            for (String[] t : new String[][] {{"defects", "defect"}, {"requirements", "requirement"}, {"tests", "test"}}) {
                TabDto.Link link = real.shapeFor(PROJECT, "defects", "defect-links", t[0], "first-endpoint-id");
                assertThat(link.ownerField()).isEqualTo("first-endpoint-id");
                assertThat(link.targetField()).isEqualTo("second-endpoint-id");
                assertThat(link.fixed()).containsExactly(entry("second-endpoint-type", t[1]));
            }
        }

        @Test
        @DisplayName("a link nobody offers is refused with a count of zero")
        void unofferedIsRefused() throws IOException {
            requirementRelations();

            // Coverage exists, but never towards defects — the target narrows, it does not widen.
            assertThatThrownBy(() -> real.shapeFor(PROJECT, "requirements", "requirement-coverages",
                    "defects", null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("found 0");
            // An owner field that matches nothing is also zero, not a fallback to the unnarrowed set.
            assertThatThrownBy(() -> real.shapeFor(PROJECT, "requirements", "req-traces",
                    "requirements", "no-such-field"))
                    .hasMessageContaining("found 0");
        }
    }
}
