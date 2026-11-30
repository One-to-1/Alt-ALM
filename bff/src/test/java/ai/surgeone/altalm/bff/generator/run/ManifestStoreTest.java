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
