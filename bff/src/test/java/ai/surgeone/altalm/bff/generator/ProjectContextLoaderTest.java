package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmUser;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.metadata.AlmList;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.MetadataUnavailableException;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmTreeRoots;
import ai.surgeone.altalm.bff.api.LinkShapes;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.api.TabService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Strict loading: a refused project costs zero ALM calls, and every metadata gap is a refusal
 * naming what was missing — except an empty test-subtype list, which probe 4's body tolerates.
 */
class ProjectContextLoaderTest {

    private static final AlmProjectRef SANDBOX = new AlmProjectRef("DOM", "SANDBOX");
    private static final AlmProjectRef OTHER = new AlmProjectRef("DOM", "OTHER-TEAM");
    private static final TabDto.Link COVERAGE = new TabDto.Link("requirement-coverages", "requirement-id",
            "test-id", Map.of("entity-type", "test"));
    private static final TabDto.Link TRACE = new TabDto.Link("req-traces", "from-req-id", "to-req-id", Map.of());

    private AlmMetadataCatalog catalog;
    private AlmEntityClient entities;
    private LinkShapes links;
    private ProjectContextLoader loader;

    /** Root query answers per (collection, parent-id), as probe 15/42 saw on the sandbox. */
    private AlmTreeRoots.RootQuery roots = (collection, parentId) -> switch (collection + "@" + parentId) {
        case "requirements@-1" -> List.of(new AlmTreeRoots.Row("0", "Requirements"));
        // probe 42: test-folders answers NOTHING for -1; the fallback to 0 finds the root.
        case "test-folders@0" -> List.of(new AlmTreeRoots.Row("2", "Subject"));
        // probe 42/43: release-folders answers -1 with the "Releases" root, id 1.
        case "release-folders@-1" -> List.of(new AlmTreeRoots.Row("1", "Releases"));
        // probe 15: test-set-folders answers -1 with "Root", id 0 (its 0 query is the Recycle Bin trap).
        case "test-set-folders@-1" -> List.of(new AlmTreeRoots.Row("0", "Root"));
        default -> List.of();
    };

    @BeforeEach
    void setUp() {
        catalog = mock(AlmMetadataCatalog.class);
        entities = mock(AlmEntityClient.class);
        links = mock(LinkShapes.class);
        AlmAccessPolicy policy = new AlmAccessPolicy(SANDBOX, Set.of(OTHER));
        GeneratorProperties props = new GeneratorProperties();
        props.setAllowedProjects(List.of("@sandbox"));
        loader = new ProjectContextLoader(catalog, entities, links, new GeneratorGate(props, policy));

        when(entities.treeRoots(SANDBOX)).thenAnswer(inv -> new AlmTreeRoots(roots));
        when(catalog.typesStrict(SANDBOX, "requirement")).thenReturn(List.of(
                new AlmEntityType("1", "Folder", Optional.of(false)),
                new AlmEntityType("3", "Functional", Optional.of(true))));
        when(catalog.typesStrict(SANDBOX, "test")).thenReturn(List.of(new AlmEntityType("MANUAL", "MANUAL")));
        when(catalog.listsStrict(SANDBOX)).thenReturn(Map.of(1, new AlmList(1, "YesNo", List.of())));
        when(links.shapeFor(SANDBOX, "requirements", "requirement-coverages", "tests", null)).thenReturn(COVERAGE);
        when(links.shapeFor(SANDBOX, "requirements", "req-traces", "requirements", "from-req-id")).thenReturn(TRACE);
        for (String[] t : new String[][] {{"defects", "defect"}, {"requirements", "requirement"}, {"tests", "test"}}) {
            when(links.shapeFor(SANDBOX, "defects", "defect-links", t[0], "first-endpoint-id")).thenReturn(
                    new TabDto.Link("defect-links", "first-endpoint-id", "second-endpoint-id",
                            Map.of("second-endpoint-type", t[1])));
        }
        when(catalog.usersStrict(SANDBOX)).thenReturn(List.of(new AlmUser("u2", "", true),
                new AlmUser("u1", "", true), new AlmUser("gone", "", false)));
        when(catalog.fields(SANDBOX, "defect")).thenReturn(List.of(
                lookup("severity", 279, true), lookup("priority", 298, false),
                new FieldDescriptor("name", "BG_SUMMARY", AlmFieldType.STRING, "Summary", true, true, true,
                        false, false, true, true, true, 0, 255)));
    }

    private static FieldDescriptor lookup(String name, int listId, boolean required) {
        return new FieldDescriptor(name, "BG_" + name.toUpperCase(), AlmFieldType.LOOKUP_LIST, name, required,
                true, true, false, false, true, true, true, listId, 70);
    }

    @Test
    @DisplayName("S7: users are the ACTIVE ones, sorted; defect lookups keep list and required flag")
    void s7Reads() {
        ProjectContext ctx = loader.load(SANDBOX);
        assertThat(ctx.users()).containsExactly("u1", "u2");
        assertThat(ctx.defectLookups()).containsOnlyKeys("priority", "severity");
        assertThat(ctx.defectLookups().get("severity")).isEqualTo(new ProjectContext.LookupField(279, true));
        assertThat(ctx.linkShapes()).containsKeys("defect-links>defects", "defect-links>requirements",
                "defect-links>tests");
    }

    @Test
    @DisplayName("S7: a failed users read is METADATA_UNAVAILABLE; an EMPTY one is only unverified")
    void s7Users() {
        when(catalog.usersStrict(SANDBOX)).thenReturn(List.of());
        assertThat(loader.load(SANDBOX).unverified()).anySatisfy(u -> assertThat(u).contains("no active user"));
        when(catalog.usersStrict(SANDBOX)).thenThrow(new MetadataUnavailableException("x", null));
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.METADATA_UNAVAILABLE);
    }

    @Test
    @DisplayName("S7: a missing defect-link shape is unverified, not a refusal; a failed defect-field read refuses")
    void s7Shapes() {
        when(links.shapeFor(SANDBOX, "defects", "defect-links", "tests", "first-endpoint-id"))
                .thenThrow(new IllegalArgumentException("found 0"));
        ProjectContext ctx = loader.load(SANDBOX);
        assertThat(ctx.linkShapes()).doesNotContainKey("defect-links>tests");
        assertThat(ctx.unverified()).anySatisfy(u -> assertThat(u).contains("towards tests"));
        when(catalog.fields(SANDBOX, "defect")).thenThrow(new IllegalStateException("x"));
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.METADATA_UNAVAILABLE);
    }

    private static Refusal.Code codeOf(Runnable r) {
        try {
            r.run();
        } catch (GeneratorRefusedException e) {
            return e.refusal().code();
        }
        throw new AssertionError("expected a refusal");
    }

    @Test
    @DisplayName("AC1: a project that is not allowlisted causes zero ALM calls — not even a metadata read")
    void refusedProjectCostsNothing() {
        assertThat(codeOf(() -> loader.load(OTHER))).isEqualTo(Refusal.Code.NOT_ALLOWLISTED);
        verifyNoInteractions(catalog, entities, links);
    }

    @Test
    @DisplayName("the happy path: roots via -1 then 0, invalidate first, everything in the context")
    void loads() {
        ProjectContext ctx = loader.load(SANDBOX);

        assertThat(ctx.rootIds()).containsEntry("requirements", "0").containsEntry("test-folders", "2")
                .containsEntry("release-folders", "1");
        assertThat(ctx.linkShapes()).containsEntry("requirement-coverages", COVERAGE).containsEntry("req-traces", TRACE);
        assertThat(ctx.testTypes()).extracting(AlmEntityType::id).containsExactly("MANUAL");
        assertThat(ctx.unverified()).isEmpty();
        assertThat(ctx.fingerprint()).matches("[0-9a-f]{64}");
        assertThat(ctx.rootIds()).containsEntry("test-set-folders", "0");
        // P4b: discovered but NOT signed, so every pre-P4b run keeps its digest and stays resumable.
        assertThat(ctx.fingerprintModel().toString()).doesNotContain("test-set-folders");

        InOrder order = inOrder(catalog, entities);
        order.verify(catalog).invalidate(SANDBOX);
        order.verify(entities).treeRoots(SANDBOX);
        order.verify(catalog).typesStrict(SANDBOX, "requirement");
    }

    @Test
    @DisplayName("a failed subtype read is METADATA_UNAVAILABLE, and its cause text is not in the detail")
    void typesFailure() {
        when(catalog.typesStrict(SANDBOX, "requirement"))
                .thenThrow(new MetadataUnavailableException("x", new RuntimeException("https://host/qcbin/DOM/SANDBOX")));
        GeneratorRefusedException e = refusal(() -> loader.load(SANDBOX));
        assertThat(e.refusal().code()).isEqualTo(Refusal.Code.METADATA_UNAVAILABLE);
        assertThat(e.refusal().detail()).doesNotContain("SANDBOX").doesNotContain("qcbin");

        // doReturn: re-stubbing with when() would invoke the stub that now throws.
        doReturn(List.of(new AlmEntityType("3", "F", Optional.of(true)))).when(catalog).typesStrict(SANDBOX, "requirement");
        doThrow(new MetadataUnavailableException("x", null)).when(catalog).typesStrict(SANDBOX, "test");
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.METADATA_UNAVAILABLE);
    }

    @Test
    @DisplayName("no requirement subtypes, or none with direct coverage, is a refusal")
    void requirementTypesMustAllowCoverage() {
        when(catalog.typesStrict(SANDBOX, "requirement")).thenReturn(List.of());
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.METADATA_UNAVAILABLE);

        when(catalog.typesStrict(SANDBOX, "requirement")).thenReturn(List.of(
                new AlmEntityType("1", "Folder", Optional.of(false)),
                new AlmEntityType("9", "Unknown flag")));
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.METADATA_UNAVAILABLE);
    }

    @Test
    @DisplayName("empty test subtypes is NOT a refusal — it becomes an unverified entry")
    void emptyTestTypes() {
        when(catalog.typesStrict(SANDBOX, "test")).thenReturn(List.of());
        ProjectContext ctx = loader.load(SANDBOX);
        assertThat(ctx.testTypes()).isEmpty();
        assertThat(ctx.unverified()).singleElement().asString().contains("test subtypes");
    }

    @Test
    @DisplayName("a failed list read is METADATA_UNAVAILABLE")
    void listsFailure() {
        when(catalog.listsStrict(SANDBOX)).thenThrow(new MetadataUnavailableException("x", null));
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.METADATA_UNAVAILABLE);
    }

    @Test
    @DisplayName("an ambiguous or absent root is ROOT_UNRESOLVED; so is a root that is not a record id")
    void rootFailures() {
        roots = (collection, parentId) -> List.of(new AlmTreeRoots.Row("7", "a"), new AlmTreeRoots.Row("8", "b"));
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.ROOT_UNRESOLVED);

        roots = (collection, parentId) -> { throw new IllegalStateException("read failed"); };
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.ROOT_UNRESOLVED);

        // The -1 sentinel above a root is not a row (probe 27); a root reporting it is refused.
        roots = (collection, parentId) -> parentId == -1 ? List.of(new AlmTreeRoots.Row("-1", "x")) : List.of();
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.ROOT_UNRESOLVED);
    }

    @Test
    @DisplayName("no single coverage link shape is METADATA_UNAVAILABLE — never a hand-built fallback")
    void noLinkShape() {
        when(links.shapeFor(eq(SANDBOX), anyString(), anyString(), anyString(), isNull()))
                .thenThrow(new IllegalArgumentException("expected exactly one link shape, found 0"));
        assertThat(codeOf(() -> loader.load(SANDBOX))).isEqualTo(Refusal.Code.METADATA_UNAVAILABLE);
    }

    @Test
    @DisplayName("the same metadata gives the same fingerprint; a changed subtype list gives another")
    void fingerprint() {
        String first = loader.load(SANDBOX).fingerprint();
        assertThat(loader.load(SANDBOX).fingerprint()).isEqualTo(first);
        when(catalog.typesStrict(any(), eq("test"))).thenReturn(List.of(new AlmEntityType("FLOW", "FLOW")));
        assertThat(loader.load(SANDBOX).fingerprint()).isNotEqualTo(first);
    }

    @Test
    @DisplayName("LinkShapes is read-only by construction: nothing write-capable behind it")
    void linkShapesCannotWrite() {
        List<Class<?>> fieldTypes = Arrays.stream(LinkShapes.class.getDeclaredFields())
                .<Class<?>>map(Field::getType).toList();
        assertThat(fieldTypes).containsExactly(TabService.class);
    }

    private static GeneratorRefusedException refusal(Runnable r) {
        try {
            r.run();
        } catch (GeneratorRefusedException e) {
            return e;
        }
        throw new AssertionError("expected a refusal");
    }

    @Test
    @DisplayName("S6: no traceability shape is not a refusal — the context says so, and plans no traces")
    void noTraceShapeIsUnverifiedNotRefused() {
        when(links.shapeFor(SANDBOX, "requirements", "req-traces", "requirements", "from-req-id"))
                .thenThrow(new IllegalArgumentException("expected exactly one link shape, found 0"));

        ProjectContext ctx = loader.load(SANDBOX);

        assertThat(ctx.linkShapes()).containsKey("requirement-coverages").doesNotContainKey("req-traces");
        assertThat(ctx.unverified()).anyMatch(u -> u.contains("traceability"));
    }
}
