package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Adding a test to a test set (P3): the instance type is derived, never guessed. */
class InstanceServiceTest {

    /** The sandbox's own list (2026-12-02) — note the two that break a prefix rule. */
    static final List<AlmEntityType> TYPES = java.util.stream.Stream.of(
                    "hp.qc.test-instance.MANUAL", "hp.qc.test-instance.QUICKTEST_TEST",
                    "hp.qc.test-instance.external-test", "custom.test-instance.LEANFT-TEST")
            .map(id -> new AlmEntityType(id, id, Optional.empty())).toList();

    @Test
    @DisplayName("matches on the last segment, ignoring case: MANUAL, EXTERNAL-TEST, LEANFT-TEST")
    void derives() {
        assertThat(InstanceService.instanceTypeFor(TYPES, "MANUAL")).isEqualTo("hp.qc.test-instance.MANUAL");
        assertThat(InstanceService.instanceTypeFor(TYPES, "EXTERNAL-TEST")).isEqualTo("hp.qc.test-instance.external-test");
        assertThat(InstanceService.instanceTypeFor(TYPES, "LEANFT-TEST")).isEqualTo("custom.test-instance.LEANFT-TEST");
    }

    @Test
    @DisplayName("a test type with no instance type is refused, not given a guessed one")
    void refusesUnknown() {
        assertThatThrownBy(() -> InstanceService.instanceTypeFor(TYPES, "FLOW"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("FLOW");
        assertThatThrownBy(() -> InstanceService.instanceTypeFor(TYPES, ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("creates one instance: cycle-id = the TEST SET, test-id, the derived subtype; verified by set + test")
    void creates() {
        RecordService records = mock(RecordService.class);
        AlmEntityClient reads = mock(AlmEntityClient.class);
        AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
        when(reads.page(any(), eq("tests"), any())).thenReturn(new AlmEntityPage(List.of(new AlmEntityPage.AlmEntity(
                "test", Map.of("id", List.of("44"), "subtype-id", List.of("MANUAL")), 0, "Success", "")), 1));
        when(metadata.types(any(), eq("test-instance"))).thenReturn(TYPES);
        AlmProjectRef p = new AlmProjectRef("DOM", "PROJ");

        new InstanceService(records, reads, metadata).add(p, "501", "44");

        verify(records).create(p, "test-instances",
                Map.of("cycle-id", List.of("501"), "test-id", List.of("44"),
                        "subtype-id", List.of("hp.qc.test-instance.MANUAL")),
                Map.of("cycle-id", "501", "test-id", "44"));
    }

    @Test
    @DisplayName("review #15: a caller that knows the test's type (the generator) costs no read")
    void knownTypeSkipsRead() {
        RecordService records = mock(RecordService.class);
        AlmEntityClient reads = mock(AlmEntityClient.class);
        AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
        when(metadata.types(any(), eq("test-instance"))).thenReturn(TYPES);
        AlmProjectRef p = new AlmProjectRef("DOM", "PROJ");

        new InstanceService(records, reads, metadata).add(p, "501", "44", "EXTERNAL-TEST");

        verify(reads, never()).page(any(), any(), any());
        verify(records).create(p, "test-instances",
                Map.of("cycle-id", List.of("501"), "test-id", List.of("44"),
                        "subtype-id", List.of("hp.qc.test-instance.external-test")),
                Map.of("cycle-id", "501", "test-id", "44"));
    }

    @Test
    @DisplayName("bad ids are refused before anything is read or written")
    void badIds() {
        RecordService records = mock(RecordService.class);
        AlmEntityClient reads = mock(AlmEntityClient.class);
        InstanceService s = new InstanceService(records, reads, mock(AlmMetadataCatalog.class));
        assertThatThrownBy(() -> s.add(new AlmProjectRef("DOM", "PROJ"), "5;1", "44"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(reads, never()).page(any(), any(), any());
    }
}
