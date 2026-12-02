package ai.surgeone.altalm.bff.generator.run;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.generator.GeneratorProperties;
import ai.surgeone.altalm.bff.generator.GeneratorRefusedException;
import ai.surgeone.altalm.bff.generator.Refusal;
import ai.surgeone.altalm.bff.generator.RowOutcome;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The write-ahead manifest on disk: round trip, pseudonymity, torn lines, refusals. */
class ManifestStoreTest {

    private static final AlmProjectRef PROJECT = new AlmProjectRef("REALDOMAIN", "REALPROJECT");
    private static final Instant AT = Instant.parse("2026-11-30T10:15:30Z");

    @TempDir
    Path dir;

    private ManifestStore store() {
        GeneratorProperties p = new GeneratorProperties();
        p.setManifestDir(dir.resolve("runs"));
        return new ManifestStore(p);
    }

    static ManifestLine.Header header(String runId, AlmProjectRef project) {
        return new ManifestLine.Header(ManifestLine.VERSION, runId, -7_000_000_000_123L, "digest-1",
                project.pseudonym(), "ALTALM-GEN", new GenerationPlan.Counts(1, 2, 3),
                new GenerationPlan.Density(0.5), "MANUAL", LocalDate.of(2026, 1, 1), 12, AT);
    }

    private static List<ManifestLine> everyOtherKind() {
        return List.of(
                new ManifestLine.Intent(1, "TFLD-001", "test-folders", AT),
                new ManifestLine.Settled(1, "TFLD-001", "test-folders", RowOutcome.Kind.COMMITTED, "1001",
                        "COMMITTED", false, false, "", 120, 1, AT),
                new ManifestLine.Settled(2, "COV-001", "requirement-coverages",
                        RowOutcome.Kind.VERIFIED_UNKNOWN, "77", "UNKNOWN", true, false, "qccore.general-error",
                        900, 2, AT),
                new ManifestLine.Halted("REQ-002", RowOutcome.Kind.UNRESOLVED_UNKNOWN, "qccore.x",
                        "a detail with \"quotes\" and a\nnewline", AT),
                new ManifestLine.Resumed(AT),
                new ManifestLine.Settled(3, "REQ-002", "requirements", RowOutcome.Kind.RECOVERED, "1003",
                        null, false, false, "", 40, 1, AT),
                new ManifestLine.Finished(AT));
    }

    @Test
    @DisplayName("every line type round-trips through the file")
    void roundTrip() {
        ManifestStore store = store();
        try (Manifest m = store.create(header("000001", PROJECT))) {
            everyOtherKind().forEach(m::append);
        }
        try (Manifest reopened = store.open("000001").orElseThrow()) {
            assertThat(reopened.header()).isEqualTo(header("000001", PROJECT));
            assertThat(reopened.lines().subList(1, reopened.lines().size())).isEqualTo(everyOtherKind());
            assertThat(reopened.finished()).isTrue();
            assertThat(reopened.settledRows()).containsOnlyKeys("TFLD-001", "COV-001", "REQ-002");
            assertThat(reopened.attemptedKeys()).containsExactly("TFLD-001");
            assertThat(reopened.header().planFor(PROJECT).seed()).isEqualTo(-7_000_000_000_123L);
        }
        assertThat(store.list()).extracting(ManifestLine.Header::runId).containsExactly("000001");
    }

    @Test
    @DisplayName("S6: the header keeps every tree, release and trace count and the container subtype")
    void s6HeaderRoundTrip() {
        ManifestLine.Header h = new ManifestLine.Header(ManifestLine.VERSION, "000002", 5L, "digest-2",
                PROJECT.pseudonym(), "ALTALM-GEN", new GenerationPlan.Counts(1, 2, 3, 3, 2, 1, 2, 3, 4),
                new GenerationPlan.Density(0.5, 0.25), "MANUAL", "1", LocalDate.of(2026, 1, 1), 40, AT);
        ManifestStore store = store();
        store.create(h).close();
        try (Manifest reopened = store.open("000002").orElseThrow()) {
            assertThat(reopened.header()).isEqualTo(h);
            GenerationPlan plan = reopened.header().planFor(PROJECT);
            assertThat(plan.counts()).isEqualTo(h.counts());
            assertThat(plan.density().tracesPerRequirement()).isEqualTo(0.25);
            assertThat(plan.options().containerTypeId()).isEqualTo("1");
        }
    }

    @Test
    @DisplayName("an S7 header round-trips: test chain, defects, densities and the lookup option")
    void s7HeaderRoundTrip() {
        ManifestLine.Header h = new ManifestLine.Header(ManifestLine.VERSION, "000004", 6L, "digest-4",
                PROJECT.pseudonym(), "ALTALM-GEN", new GenerationPlan.Counts(1, 2, 3, 1, 0, 0, 0, 0, 0, 3, 2, 4),
                new GenerationPlan.Density(0.5, 0, 0.25, 0.75), "MANUAL", null, List.of("severity"),
                LocalDate.of(2026, 1, 1), 40, AT);
        ManifestStore store = store();
        store.create(h).close();
        try (Manifest reopened = store.open("000004").orElseThrow()) {
            assertThat(reopened.header()).isEqualTo(h);
            GenerationPlan plan = reopened.header().planFor(PROJECT);
            assertThat(plan.counts().defects()).isEqualTo(4);
            assertThat(plan.density().defectLinkDensity()).isEqualTo(0.75);
            assertThat(plan.options().defectLookupFields()).containsExactly("severity");
        }
    }

    @Test
    @DisplayName("a header written before S6 still reads, as the flat, release-free plan it was")
    void preS6HeaderReads() throws Exception {
        String old = "{\"type\":\"header\",\"v\":1,\"runId\":\"000003\",\"seed\":\"9\",\"digest\":\"d\","
                + "\"project\":\"" + PROJECT.pseudonym() + "\",\"prefix\":\"ALTALM-GEN\",\"testFolders\":1,"
                + "\"testsPerFolder\":2,\"requirements\":3,\"coveragePerRequirement\":0.5,"
                + "\"testSubtypeId\":\"MANUAL\",\"dateAnchor\":null,\"totalRows\":9,"
                + "\"startedAt\":\"2026-11-30T10:15:30Z\"}";
        ManifestLine line = ManifestCodec.read(old);
        assertThat(line).isInstanceOf(ManifestLine.Header.class);
        ManifestLine.Header h = (ManifestLine.Header) line;
        assertThat(h.counts()).isEqualTo(new GenerationPlan.Counts(1, 2, 3));
        assertThat(h.density()).isEqualTo(new GenerationPlan.Density(0.5));
        assertThat(h.containerTypeId()).isNull();
    }

    @Test
    @DisplayName("P5: the rich-text option round-trips, and a header without it reads as plain")
    void richTextRoundTrips() {
        var h = new ManifestLine.Header(ManifestLine.VERSION, "000005", 9L, "d", PROJECT.pseudonym(), "ALTALM-GEN",
                new GenerationPlan.Counts(1, 2, 3), new GenerationPlan.Density(0), "MANUAL", null, null, true,
                null, 9, java.time.Instant.parse("2026-12-02T10:00:00Z"));
        ManifestLine.Header back = (ManifestLine.Header) ManifestCodec.read(ManifestCodec.write(h));
        assertThat(back.richText()).isTrue();
        assertThat(back.planFor(PROJECT).options().richText()).isTrue();
        String old = ManifestCodec.write(h).replace(",\"richText\":true", "");
        assertThat(old).doesNotContain("richText");
        assertThat(((ManifestLine.Header) ManifestCodec.read(old)).richText()).isFalse();
    }

    @Test
    @DisplayName("⚠️ the file holds the pseudonym and never the domain or project name")
    void pseudonymOnly() throws Exception {
        ManifestStore store = store();
        try (Manifest m = store.create(header("000002", PROJECT))) {
            everyOtherKind().forEach(m::append);
        }
        String text = Files.readString(dir.resolve("runs").resolve("000002.jsonl"));
        assertThat(text).contains(PROJECT.pseudonym())
                .doesNotContain("REALDOMAIN").doesNotContain("REALPROJECT");
        assertThat(text.lines()).hasSize(1 + everyOtherKind().size());
        assertThat(text).contains("\"seed\":\"-7000000000123\"");
    }

    @Test
    @DisplayName("a torn last line is ignored on read and cut off before the next append")
    void tornLastLine() throws Exception {
        ManifestStore store = store();
        try (Manifest m = store.create(header("000003", PROJECT))) {
            m.append(new ManifestLine.Intent(1, "REQ-001", "requirements", AT));
        }
        Path file = dir.resolve("runs").resolve("000003.jsonl");
        Files.writeString(file, "{\"type\":\"settled\",\"seq\":1,\"ke", StandardOpenOption.APPEND);

        try (Manifest m = store.open("000003").orElseThrow()) {
            assertThat(m.lines()).hasSize(2);
            assertThat(m.attemptedKeys()).containsExactly("REQ-001");
            assertThat(m.settledRows()).isEmpty();
            m.append(new ManifestLine.Finished(AT));
        }
        try (Manifest m = store.open("000003").orElseThrow()) {
            assertThat(m.lines()).hasSize(3);
            assertThat(m.lines().getLast()).isInstanceOf(ManifestLine.Finished.class);
        }
        assertThat(Files.readString(file, StandardCharsets.UTF_8)).doesNotContain("\"ke\n");
    }

    @Test
    @DisplayName("a complete line that does not parse is corruption, refused loudly")
    void corruptMiddleLine() throws Exception {
        ManifestStore store = store();
        store.create(header("000004", PROJECT)).close();
        Files.writeString(dir.resolve("runs").resolve("000004.jsonl"), "garbage\n", StandardOpenOption.APPEND);
        assertThatThrownBy(() -> store.open("000004")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("corrupt");
    }

    @Test
    @DisplayName("a run id is never reused: RUN_EXISTS")
    void runExists() {
        ManifestStore store = store();
        store.create(header("000005", PROJECT)).close();
        assertThatThrownBy(() -> store.create(header("000005", PROJECT)))
                .isInstanceOf(GeneratorRefusedException.class)
                .satisfies(e -> assertThat(((GeneratorRefusedException) e).refusal().code())
                        .isEqualTo(Refusal.Code.RUN_EXISTS));
    }

    @Test
    @DisplayName("openFor refuses another project's manifest with PROJECT_MISMATCH, and an unknown run")
    void openForProject() {
        ManifestStore store = store();
        store.create(header("000006", PROJECT)).close();

        store.openFor(PROJECT, "000006").close();
        assertThatThrownBy(() -> store.openFor(new AlmProjectRef("REALDOMAIN", "OTHER"), "000006"))
                .isInstanceOf(GeneratorRefusedException.class)
                .satisfies(e -> {
                    Refusal r = ((GeneratorRefusedException) e).refusal();
                    assertThat(r.code()).isEqualTo(Refusal.Code.PROJECT_MISMATCH);
                    assertThat(r.detail()).doesNotContain("REALDOMAIN").doesNotContain("OTHER");
                });
        assertThatThrownBy(() -> store.openFor(PROJECT, "999999"))
                .isInstanceOf(GeneratorRefusedException.class);
    }

    @Test
    @DisplayName("run ids that are not plain tokens cannot name a file")
    void runIdIsAToken() {
        assertThatThrownBy(() -> store().open("../escape")).isInstanceOf(IllegalArgumentException.class);
        assertThat(store().open("nothing-here")).isEmpty();
    }
}
