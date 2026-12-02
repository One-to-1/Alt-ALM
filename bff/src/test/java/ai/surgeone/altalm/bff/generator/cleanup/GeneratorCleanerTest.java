package ai.surgeone.altalm.bff.generator.cleanup;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.api.LinkService;
import ai.surgeone.altalm.bff.api.RecordService;
import ai.surgeone.altalm.bff.api.WriteDto;
import ai.surgeone.altalm.bff.generator.GeneratorFixtures;
import ai.surgeone.altalm.bff.generator.GenEntity;
import ai.surgeone.altalm.bff.generator.GeneratorGate;
import ai.surgeone.altalm.bff.generator.GeneratorRefusedException;
import ai.surgeone.altalm.bff.generator.GeneratorWriter;
import ai.surgeone.altalm.bff.generator.Refusal;
import ai.surgeone.altalm.bff.generator.RowOutcome;
import ai.surgeone.altalm.bff.generator.WritePermit;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.run.Manifest;
import ai.surgeone.altalm.bff.generator.run.ManifestLine;
import ai.surgeone.altalm.bff.generator.run.ManifestStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Modifier;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link GeneratorCleaner}: preview and delete exactly one run's rows. ALM is an in-memory table
 * behind a mocked {@link AlmEntityClient} (which interprets the one-clause queries the cleaner sends)
 * and a mocked {@link RecordService} (whose delete removes the row). The writer and gate are real.
 */
class GeneratorCleanerTest {

    private static final AlmProjectRef SANDBOX = new AlmProjectRef("DOMAINX", "SANDBOXPROJ");
    private static final AlmProjectRef OTHER = new AlmProjectRef("DOMAINX", "OTHERPROJ");
    private static final String RUN = "abc123";
    private static final String P = "ALTALM-GEN-" + RUN + "-";

    @TempDir
    Path dir;

    /** collection → id → fields. */
    private final Map<String, Map<String, Map<String, String>>> alm = new LinkedHashMap<>();
    /** Every query string sent, as {@code collection?decoded-query}. */
    private final List<String> queries = new ArrayList<>();
    /** Every delete sent, as {@code collection/id}. */
    private final List<String> deletes = new ArrayList<>();
    /** Ids whose delete ALM refuses (and leaves the row). */
    private final Set<String> refuseDelete = new HashSet<>();
    /** Ids whose delete answers an unverified 5xx but commits. */
    private final Set<String> unknownDelete = new HashSet<>();

    private final AlmEntityClient entities = mock(AlmEntityClient.class);
    private final RecordService records = mock(RecordService.class);
    private GeneratorGate gate;
    private ManifestStore store;
    private GeneratorCleaner cleaner;

    @BeforeEach
    void setUp() {
        var props = GeneratorFixtures.executingProperties(dir);
        gate = GeneratorFixtures.gate(props, SANDBOX);
        store = new ManifestStore(props);
        GeneratorWriter writer = new GeneratorWriter(gate, records, mock(LinkService.class));
        cleaner = new GeneratorCleaner(gate, writer, store, entities);

        when(entities.pageAll(any(), anyString(), any(), anyInt())).thenAnswer(inv ->
                query(inv.getArgument(1), inv.getArgument(2)));
        when(records.delete(any(), anyString(), anyString())).thenAnswer(inv -> {
            String collection = inv.getArgument(1);
            String id = inv.getArgument(2);
            deletes.add(collection + "/" + id);
            if (refuseDelete.contains(id)) {
                return new WriteDto.WriteResponse("REJECTED", null, false, false, "qccore.x", "refused", List.of());
            }
            alm.getOrDefault(collection, Map.of()).remove(id);
            if (unknownDelete.contains(id)) {
                return new WriteDto.WriteResponse("UNKNOWN", null, false, false, "", "500", List.of());
            }
            return new WriteDto.WriteResponse("COMMITTED", id, false, false, "", "", List.of());
        });
        when(records.findByIdentity(any(), anyString(), anyMap())).thenAnswer(inv -> {
            Map<String, String> identity = inv.getArgument(2);
            String id = identity.get("id");
            return alm.getOrDefault((String) inv.getArgument(1), Map.of()).containsKey(id) ? List.of(id) : List.of();
        });
    }

    // ---------------------------------------------------------------------------------- fake ALM

    private void put(String collection, String id, String... kv) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("id", id);
        for (int i = 0; i < kv.length; i += 2) {
            f.put(kv[i], kv[i + 1]);
        }
        alm.computeIfAbsent(collection, c -> new LinkedHashMap<>()).put(id, f);
    }

    private static final Pattern CLAUSE = Pattern.compile("query=\\{([a-z-]+)\\[(.*)]}");

    private List<AlmEntityPage.AlmEntity> query(String collection, AlmQuery q) {
        String decoded = URLDecoder.decode(q.toQueryString(), StandardCharsets.UTF_8);
        queries.add(collection + decoded);
        Matcher m = CLAUSE.matcher(decoded.split("&")[0].substring(1));
        assertThat(m.matches()).as(decoded).isTrue();
        String field = m.group(1);
        String cond = m.group(2);
        List<AlmEntityPage.AlmEntity> out = new ArrayList<>();
        for (Map<String, String> row : alm.getOrDefault(collection, Map.of()).values()) {
            String v = row.getOrDefault(field, "");
            boolean hit = cond.endsWith("*")
                    ? v.toUpperCase().startsWith(cond.substring(0, cond.length() - 1).toUpperCase())
                    : Arrays.asList(cond.split(" OR ")).contains(v);
            if (hit) {
                Map<String, List<String>> fields = new LinkedHashMap<>();
                row.forEach((k, val) -> fields.put(k, List.of(val)));
                out.add(new AlmEntityPage.AlmEntity("x", fields, 0, "Success", ""));
            }
        }
        return out;
    }

    /** A small generated run: folder 10 ⊃ test 20, 21; requirement 30 ⊃ 31; coverage 40 = 31↔20. */
    private void seedRun() {
        put("test-folders", "10", "name", P + "TFLD-001", "parent-id", "2");
        put("tests", "20", "name", P + "TEST-001", "parent-id", "10");
        put("tests", "21", "name", P + "TEST-002", "parent-id", "10");
        put("requirements", "30", "name", P + "REQ-001", "parent-id", "0");
        put("requirements", "31", "name", P + "REQ-002", "parent-id", "30");
        put("requirement-coverages", "40", "requirement-id", "31", "test-id", "20");
    }

    private void writeManifest(AlmProjectRef project) {
        var header = new ManifestLine.Header(ManifestLine.VERSION, RUN, 42L, "d", project.pseudonym(),
                "ALTALM-GEN", new GenerationPlan.Counts(1, 2, 2), new GenerationPlan.Density(0.5),
                "MANUAL", null, 6, Instant.EPOCH);
        try (Manifest m = store.create(header)) {
            String[][] rows = {
                    {"test-folders", "10", "F1"}, {"tests", "20", "T1"}, {"tests", "21", "T2"},
                    {"requirements", "30", "R1"}, {"requirements", "31", "R2"},
                    {"requirement-coverages", "40", "C1"}};
            for (int i = 0; i < rows.length; i++) {
                m.append(new ManifestLine.Settled(i + 1, rows[i][2], rows[i][0], RowOutcome.Kind.COMMITTED,
                        rows[i][1], "COMMITTED", false, false, "", 1, 1, Instant.EPOCH));
            }
        }
    }

    private CleanupResult run(CleanupPreview preview) {
        WritePermit permit = gate.permitCleanup(SANDBOX, preview.digest(), preview.runId(), preview.digest());
        return cleaner.execute(permit, preview);
    }

    private static List<String> refs(CleanupPreview p) {
        return p.items().stream().map(i -> i.collection() + "/" + i.id()).toList();
    }

    // ---------------------------------------------------------------------------------- replay

    @Test
    @DisplayName("replay deletes in exactly the reverse of the Settled order, and everything goes")
    void replayIsReverseOrder() {
        seedRun();
        writeManifest(SANDBOX);

        CleanupPreview preview = cleaner.previewReplay(SANDBOX, RUN);
        assertThat(refs(preview)).containsExactly("requirement-coverages/40", "requirements/31",
                "requirements/30", "tests/21", "tests/20", "test-folders/10");
        assertThat(preview.refused()).isEmpty();
        assertThat(deletes).as("a preview deletes nothing").isEmpty();
        verify(records, never()).delete(any(), anyString(), anyString());

        CleanupResult result = run(preview);
        assertThat(deletes).containsExactlyElementsOf(refs(preview));
        assertThat(result.complete()).isTrue();
        assertThat(result.deleted()).isEqualTo(6);
        assertThat(alm.values()).allMatch(Map::isEmpty);
    }

    @Test
    @DisplayName("a second replay is idempotent: every row is already absent, at zero requests")
    void secondReplayIsFree() {
        seedRun();
        writeManifest(SANDBOX);
        run(cleaner.previewReplay(SANDBOX, RUN));
        queries.clear();
        deletes.clear();

        CleanupPreview again = cleaner.previewReplay(SANDBOX, RUN);
        CleanupResult result = run(again);

        assertThat(result.alreadyAbsent()).isEqualTo(6);
        assertThat(result.deleted()).isZero();
        assertThat(queries).as("tombstoned rows are not read").isEmpty();
        assertThat(deletes).isEmpty();
    }

    @Test
    @DisplayName("a delete that 500s and then verifies absent counts as done, and the run continues")
    void unknownThatIsGoneContinues() {
        seedRun();
        writeManifest(SANDBOX);
        unknownDelete.add("40");

        CleanupResult result = run(cleaner.previewReplay(SANDBOX, RUN));

        assertThat(result.complete()).isTrue();
        assertThat(result.alreadyAbsent()).isEqualTo(1);
        assertThat(result.deleted()).isEqualTo(5);
    }

    @Test
    @DisplayName("a refused delete whose row is still there stops the cleanup at that row")
    void refusedAndPresentStops() {
        seedRun();
        writeManifest(SANDBOX);
        refuseDelete.add("30");

        CleanupResult result = run(cleaner.previewReplay(SANDBOX, RUN));

        assertThat(result.stoppedAt()).hasValueSatisfying(s -> assertThat(s).startsWith("requirements/30"));
        assertThat(deletes).containsExactly("requirement-coverages/40", "requirements/31", "requirements/30");
        assertThat(alm.get("tests")).containsKeys("20", "21");
    }

    @Test
    @DisplayName("a manifest row that is no longer this run's (renamed, or an edited manifest) is refused")
    void replayChecksProvenance() {
        seedRun();
        writeManifest(SANDBOX);
        alm.get("tests").get("21").put("name", "Somebody's real test");
        alm.get("requirement-coverages").get("40").put("test-id", "999");

        CleanupPreview preview = cleaner.previewReplay(SANDBOX, RUN);

        assertThat(refs(preview)).doesNotContain("tests/21", "requirement-coverages/40");
        assertThat(preview.refused())
                .anyMatch(r -> r.startsWith("tests/21:"))
                .anyMatch(r -> r.startsWith("requirement-coverages/40:"))
                // The folder now holds a test that is not provably ours, so it stays too.
                .anyMatch(r -> r.startsWith("test-folders/10:"))
                .allMatch(r -> !r.contains("Somebody"), "a refusal never repeats a foreign row's text");
    }

    @Test
    @DisplayName("a manifest made in another project is refused before any ALM request")
    void projectMismatch() {
        writeManifest(OTHER);
        assertThatThrownBy(() -> cleaner.previewReplay(SANDBOX, RUN))
                .isInstanceOf(GeneratorRefusedException.class)
                .satisfies(e -> assertThat(((GeneratorRefusedException) e).refusal().code())
                        .isEqualTo(Refusal.Code.PROJECT_MISMATCH));
        assertThat(queries).isEmpty();
    }

    @Test
    @DisplayName("a project that is not allowlisted is refused before any request, in both modes")
    void notAllowlisted() {
        assertThatThrownBy(() -> cleaner.previewSweep(OTHER, RUN))
                .isInstanceOf(GeneratorRefusedException.class);
        assertThatThrownBy(() -> cleaner.previewReplay(OTHER, RUN))
                .isInstanceOf(GeneratorRefusedException.class);
        assertThat(queries).isEmpty();
    }

    // ---------------------------------------------------------------------------------- sweep

    @Test
    @DisplayName("the sweep needs one well-formed run id; there is no all-runs mode")
    void sweepNeedsARunId() {
        for (String bad : new String[] {null, "", " ", "*", "ABC123", "abc12", "abc123-"}) {
            assertThatThrownBy(() -> cleaner.previewSweep(SANDBOX, bad))
                    .isInstanceOf(GeneratorRefusedException.class)
                    .satisfies(e -> assertThat(((GeneratorRefusedException) e).refusal().code())
                            .isEqualTo(Refusal.Code.PLAN_INVALID));
        }
        assertThat(queries).isEmpty();
    }

    @Test
    @DisplayName("the sweep finds a run with no manifest, links first and children before parents")
    void sweepWithoutManifest() {
        seedRun();
        put("tests", "99", "name", "ALTALM-GEN-ffffff-TEST-001", "parent-id", "3"); // another run

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(refs(preview)).containsExactly("requirement-coverages/40", "tests/21", "tests/20",
                "test-folders/10", "requirements/31", "requirements/30");
        CleanupResult result = run(preview);
        assertThat(result.complete()).isTrue();
        assertThat(alm.get("tests")).containsOnlyKeys("99");
    }

    @Test
    @DisplayName("the sweep never filters a nameless collection by name; links come only from swept parents")
    void sweepCascadesByForeignKeyOnly() {
        seedRun();
        put("requirements", "50", "name", "Real requirement", "parent-id", "0");
        put("requirement-coverages", "41", "requirement-id", "50", "test-id", "20");
        put("requirement-coverages", "42", "requirement-id", "31", "test-id", "777");

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(queries).filteredOn(q -> q.startsWith("requirement-coverages"))
                .isNotEmpty()
                .allMatch(q -> !q.contains("name["), "no {name[..]} on a nameless collection")
                .allMatch(q -> q.contains("requirement-id[30]") || q.contains("requirement-id[31]"),
                        "only swept requirement ids, one per query (an OR list on this FK is a 500)");
        assertThat(refs(preview)).contains("requirement-coverages/40")
                .doesNotContain("requirement-coverages/41", "requirement-coverages/42", "requirements/50");
        assertThat(preview.refused()).anyMatch(r -> r.startsWith("requirement-coverages/42"));
    }

    @Test
    @DisplayName("a row the wildcard matched without the exact prefix is reported, never deleted")
    void sweepRefusesInexactMatches() {
        seedRun();
        put("tests", "22", "name", P.toLowerCase() + "TEST-003", "parent-id", "10");

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(refs(preview)).doesNotContain("tests/22");
        assertThat(preview.refused()).anyMatch(r -> r.startsWith("tests/22"));
        // And the folder holding it stays, since it holds a row this run did not (provably) create.
        assertThat(refs(preview)).doesNotContain("test-folders/10");
    }

    @Test
    @DisplayName("a container holding somebody else's record stays, and so does every ancestor of it")
    void heldOpenContainersStay() {
        seedRun();
        put("requirements", "32", "name", P + "REQ-003", "parent-id", "31");
        put("requirements", "60", "name", "Real child", "parent-id", "32");

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(refs(preview)).doesNotContain("requirements/32", "requirements/31", "requirements/30");
        assertThat(refs(preview)).contains("tests/20", "test-folders/10");
        assertThat(preview.refused()).filteredOn(r -> r.startsWith("requirements/")).hasSize(3);
    }

    // ---------------------------------------------------------------------------------- S6

    /** S6 rows on top of {@link #seedRun}: rfld 70 ⊃ release 71 ⊃ cycle 72 + milestone 73; trace 45 = 30→31. */
    private void seedS6() {
        seedRun();
        put("release-folders", "70", "name", P + "RFLD-001", "parent-id", "1");
        put("releases", "71", "name", P + "REL-001", "parent-id", "70");
        put("release-cycles", "72", "name", P + "CYC-001", "parent-id", "71");
        put("milestones", "73", "name", P + "MS-001", "parent-id", "71");
        put("req-traces", "45", "from-req-id", "30", "to-req-id", "31");
    }

    @Test
    @DisplayName("S6 sweep: links first (coverage, traces), then every tree child-first, the release branch last")
    void sweepS6Order() {
        seedS6();

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(refs(preview)).containsExactly("requirement-coverages/40", "req-traces/45",
                "tests/21", "tests/20", "test-folders/10", "requirements/31", "requirements/30",
                "milestones/73", "release-cycles/72", "releases/71", "release-folders/70");
        assertThat(queries).filteredOn(q -> q.startsWith("req-traces"))
                .allMatch(q -> q.contains("from-req-id[30]") || q.contains("from-req-id[31]"));
        assertThat(run(preview).complete()).isTrue();
        assertThat(alm.values()).allMatch(Map::isEmpty);
    }

    @Test
    @DisplayName("S6: a trace into a requirement this run did not create is refused, never deleted")
    void foreignTraceRefused() {
        seedS6();
        put("requirements", "50", "name", "Real requirement", "parent-id", "0");
        put("req-traces", "46", "from-req-id", "31", "to-req-id", "50");

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(refs(preview)).contains("req-traces/45").doesNotContain("req-traces/46", "requirements/50");
        assertThat(preview.refused()).anyMatch(r -> r.startsWith("req-traces/46"));
    }

    @Test
    @DisplayName("S6: a release holding somebody else's cycle stays, and so does its folder")
    void heldOpenRelease() {
        seedS6();
        put("release-cycles", "80", "name", "Real cycle", "parent-id", "71");

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(refs(preview)).contains("release-cycles/72", "milestones/73")
                .doesNotContain("releases/71", "release-folders/70", "release-cycles/80");
        assertThat(preview.refused()).anyMatch(r -> r.startsWith("releases/71"))
                .anyMatch(r -> r.startsWith("release-folders/70"));
    }

    /** S6 plus the S7 chain: step 90 and parameter 91 on test 20, their step-parameter 92, defects 93/94. */
    private void seedS7() {
        seedS6();
        put("design-steps", "90", "name", P + "STEP-001", "parent-id", "20");
        put("test-parameters", "91", "name", P + "PARAM-001", "parent-id", "20");
        put("step-parameters", "92", "parent-id", "91", "used-by-owner-id", "90", "used-by-owner-type", "design-step");
        put("defects", "93", "name", P + "DEF-001");
        put("defects", "94", "name", P + "DEF-002");
        put("defect-links", "95", "first-endpoint-id", "93", "second-endpoint-id", "94", "second-endpoint-type", "defect");
        put("defect-links", "96", "first-endpoint-id", "93", "second-endpoint-id", "31",
                "second-endpoint-type", "requirement");
    }

    @Test
    @DisplayName("S7 sweep: step-parameters and defect links first, then steps and parameters before their test, defects last")
    void sweepS7Order() {
        seedS7();

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(refs(preview)).containsExactly("step-parameters/92", "defect-links/95", "defect-links/96",
                "requirement-coverages/40", "req-traces/45",
                "design-steps/90", "test-parameters/91", "tests/21", "tests/20", "test-folders/10",
                "requirements/31", "requirements/30",
                "milestones/73", "release-cycles/72", "releases/71", "release-folders/70",
                "defects/94", "defects/93");
        // S7: an OR-list on first-endpoint-id is a 500, so one query per defect.
        assertThat(queries).filteredOn(q -> q.startsWith("defect-links"))
                .allMatch(q -> q.contains("first-endpoint-id[93]") || q.contains("first-endpoint-id[94]"));
        // A defect has no parent-id, and naming it fails the whole read (S7 live run).
        assertThat(queries).filteredOn(q -> q.startsWith("defects")).noneMatch(q -> q.contains("parent-id"));
        assertThat(run(preview).complete()).isTrue();
        assertThat(alm.values()).allMatch(Map::isEmpty);
    }

    @Test
    @DisplayName("S7 replay never asks a defect for a parent-id")
    void replayDefectFields() {
        assertThat(GeneratorCleaner.namedFields(GenEntity.DEFECT)).containsExactly("id", "name");
        assertThat(GeneratorCleaner.namedFields(GenEntity.TEST)).contains("parent-id");
        // Every parentless entity really is one the resolver plans without a parent.
        for (GenEntity e : GeneratorCleaner.PARENTLESS) {
            assertThat(e.named()).isTrue();
        }
    }

    @Test
    @DisplayName("S7: a defect link to somebody else's record, or to a type the generator never links, is refused")
    void foreignDefectLinkRefused() {
        seedS7();
        put("requirements", "50", "name", "Real requirement", "parent-id", "0");
        put("defect-links", "97", "first-endpoint-id", "93", "second-endpoint-id", "50",
                "second-endpoint-type", "requirement");
        // A test set: a type the generator never links a defect to (a run became one in P6).
        put("defect-links", "98", "first-endpoint-id", "94", "second-endpoint-id", "20",
                "second-endpoint-type", "test-set");

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(refs(preview)).contains("defect-links/95").doesNotContain("defect-links/97", "defect-links/98");
        assertThat(preview.refused()).anyMatch(r -> r.startsWith("defect-links/97") && r.contains("did not create"))
                .anyMatch(r -> r.startsWith("defect-links/98") && r.contains("type"));
    }

    @Test
    @DisplayName("S7: a test holding somebody else's design step stays, with its folder and (S2) its own parts")
    void heldOpenTest() {
        seedS7();
        put("design-steps", "99", "name", "Real step", "parent-id", "20");

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        // P4b S2 (PARTS_OF): a kept test keeps its generated step 90, parameter 91 and step-parameter 92 too -
        // before S2 they were deleted out from under a test somebody was using.
        assertThat(refs(preview)).contains("tests/21")
                .doesNotContain("tests/20", "test-folders/10", "design-steps/99", "design-steps/90",
                        "test-parameters/91", "step-parameters/92");
        assertThat(preview.refused()).anyMatch(r -> r.startsWith("tests/20"))
                .anyMatch(r -> r.startsWith("test-folders/10"));
    }

    @Test
    @DisplayName("P4b review: a generated test that sits in somebody else's test set stays, with its folder")
    void heldOpenByForeignInstance() {
        seedS7();
        // Instance 77 of our test 20, in a set this run did not create (500): deleting test 20 would delete or
        // orphan it and its runs. Found through test-instances' test-id, not parent-id.
        put("test-instances", "77", "test-id", "20", "cycle-id", "500");

        CleanupPreview preview = cleaner.previewSweep(SANDBOX, RUN);

        // ALM 500s a group-by on an id-valued field (live, 2026-12-02): the check must not use one.
        org.mockito.Mockito.verify(entities, org.mockito.Mockito.never()).groups(any(), anyString(), anyString());
        assertThat(refs(preview)).contains("tests/21").doesNotContain("tests/20", "test-folders/10");
        assertThat(preview.refused()).anyMatch(r -> r.startsWith("tests/20"));
    }

    /** P4b S2: folder 10 > tests 20, 21; set folder 50 > set 51 holding instances 52 (test 20), 53 (test 21); a run on each. */
    private void seedLabRun() {
        put("test-folders", "10", "name", P + "TFLD-001", "parent-id", "2");
        put("tests", "20", "name", P + "TEST-001", "parent-id", "10");
        put("tests", "21", "name", P + "TEST-002", "parent-id", "10");
        put("design-steps", "70", "name", P + "STEP-001", "parent-id", "21");
        put("test-set-folders", "50", "name", P + "SFLD-001", "parent-id", "0");
        put("test-sets", "51", "name", P + "TSET-001", "parent-id", "50");
        put("test-instances", "52", "cycle-id", "51", "test-id", "20");
        put("test-instances", "53", "cycle-id", "51", "test-id", "21");
        put("runs", "60", "testcycl-id", "52");
        put("runs", "61", "testcycl-id", "53");
        var header = new ManifestLine.Header(ManifestLine.VERSION, RUN, 42L, "d", SANDBOX.pseudonym(),
                "ALTALM-GEN", new GenerationPlan.Counts(1, 2, 0), new GenerationPlan.Density(0),
                "MANUAL", null, 9, Instant.EPOCH);
        try (Manifest m = store.create(header)) {
            String[][] rows = {
                    {"test-folders", "10", "TFLD-001"}, {"tests", "20", "TEST-001"}, {"tests", "21", "TEST-002"},
                    {"design-steps", "70", "STEP-001"}, {"test-set-folders", "50", "SFLD-001"}, {"test-sets", "51", "TSET-001"},
                    {"test-instances", "52", "TINS-001"}, {"test-instances", "53", "TINS-002"},
                    {"runs", "60", "RUN-001"}, {"runs", "61", "RUN-002"}};
            for (int i = 0; i < rows.length; i++) {
                m.append(new ManifestLine.Settled(i + 1, rows[i][2], rows[i][0], RowOutcome.Kind.COMMITTED,
                        rows[i][1], "COMMITTED", false, false, "", 1, 1, Instant.EPOCH));
            }
        }
    }

    @Test
    @DisplayName("P4b S2: replay never deletes a run - it goes with its instance (probe 51)")
    void runsGoWithTheirInstance() {
        seedLabRun();

        CleanupPreview preview = cleaner.previewReplay(SANDBOX, RUN);

        assertThat(refs(preview)).containsExactly("test-instances/53", "test-instances/52", "test-sets/51",
                "test-set-folders/50", "design-steps/70", "tests/21", "tests/20", "test-folders/10");
        assertThat(preview.refused()).isEmpty();
    }

    @Test
    @DisplayName("P4b S2: an instance somebody ran by hand stays, with its set, its test and their folders")
    void heldOpenByForeignRun() {
        seedLabRun();
        put("runs", "62", "testcycl-id", "53");

        CleanupPreview preview = cleaner.previewReplay(SANDBOX, RUN);

        assertThat(refs(preview)).containsExactly("test-instances/52", "tests/20");
        assertThat(preview.refused()).anyMatch(r -> r.startsWith("test-instances/53"))
                .anyMatch(r -> r.startsWith("test-sets/51")).anyMatch(r -> r.startsWith("tests/21"))
                .as("a kept test keeps its steps: the foreign run was copied from them")
                .anyMatch(r -> r.startsWith("design-steps/70"));
    }

    // ---------------------------------------------------------------------------------- the gate

    @Test
    @DisplayName("execution needs a permit minted for exactly this preview")
    void permitMustMatchThePreview() {
        seedRun();
        CleanupPreview approved = cleaner.previewSweep(SANDBOX, RUN);
        put("tests", "23", "name", P + "TEST-009", "parent-id", "10");
        CleanupPreview now = cleaner.previewSweep(SANDBOX, RUN);

        assertThat(now.digest()).isNotEqualTo(approved.digest());
        assertThatThrownBy(() -> gate.permitCleanup(SANDBOX, approved.digest(), RUN, now.digest()))
                .isInstanceOf(GeneratorRefusedException.class)
                .satisfies(e -> assertThat(((GeneratorRefusedException) e).refusal().code())
                        .isEqualTo(Refusal.Code.PLAN_CHANGED));

        WritePermit forApproved = gate.permitCleanup(SANDBOX, approved.digest(), RUN, approved.digest());
        assertThatThrownBy(() -> cleaner.execute(forApproved, now))
                .isInstanceOf(GeneratorRefusedException.class);
        assertThat(deletes).isEmpty();
    }

    @Test
    @DisplayName("neither a ticket nor a preview can be constructed outside generator.cleanup")
    void noPublicConstructors() {
        for (Class<?> c : List.of(DeletionTicket.class, CleanupPreview.class)) {
            assertThat(Arrays.stream(c.getDeclaredConstructors())
                    .noneMatch(k -> Modifier.isPublic(k.getModifiers()) || Modifier.isProtected(k.getModifiers())))
                    .as(c.getSimpleName()).isTrue();
        }
    }
}
