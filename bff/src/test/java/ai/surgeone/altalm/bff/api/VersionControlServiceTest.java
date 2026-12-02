package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient.VcOperation;
import ai.surgeone.altalm.bff.alm.write.AlmWriteResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** P6 #177: check-out / check-in / undo over the documented REST operations. */
class VersionControlServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("D", "SANDBOX");
    private final AlmWriteClient writes = mock(AlmWriteClient.class);
    private final AlmEntityClient reads = mock(AlmEntityClient.class);
    private final VersionControlService service = new VersionControlService(writes, reads, new AlmAccessPolicy(P, Set.of()));

    @Test
    @DisplayName("the bodies are the reference's: check-in never overrides the last version; no comment, no body")
    void bodies() {
        assertThat(VersionControlService.body(VcOperation.CHECK_OUT, " ")).isNull();
        assertThat(VersionControlService.body(VcOperation.CHECK_OUT, "fix step 2"))
                .isEqualTo("{\"CheckOutParameters\":{\"Comment\":\"fix step 2\"}}");
        assertThat(VersionControlService.body(VcOperation.CHECK_IN, "done \"quoted\""))
                .isEqualTo("{\"CheckInParameters\":{\"Comment\":\"done \\\"quoted\\\"\",\"OverrideLastVersion\":\"false\"}}");
        assertThat(VersionControlService.body(VcOperation.CHECK_IN, null))
                .isEqualTo("{\"CheckInParameters\":{\"OverrideLastVersion\":\"false\"}}");
        assertThat(VersionControlService.body(VcOperation.UNDO_CHECK_OUT, "x")).isNull();
    }

    @Test
    @DisplayName("an operation goes to the write client; a committed one says what happened")
    void committed() {
        when(writes.versionControl(eq(P), eq("tests"), eq("57"), eq(VcOperation.UNDO_CHECK_OUT), isNull()))
                .thenReturn(AlmWriteResult.committed(null, false));
        assertThat(service.apply(P, "tests", "57", "undo-check-out", "ignored").detail()).isEqualTo("check-out undone");
    }

    @Test
    @DisplayName("a 5xx check-out is verified by reading vc-status, never assumed")
    @SuppressWarnings("unchecked")
    void unknownVerified() {
        when(writes.versionControl(any(), any(), any(), eq(VcOperation.CHECK_OUT), any()))
                .thenReturn(AlmWriteResult.unknown("qccore.general-error", "boom", false));
        when(writes.verify(any(), any())).thenAnswer(inv -> {
            AlmWriteResult r = inv.getArgument(0);
            return ((Supplier<Optional<String>>) inv.getArgument(1)).get().map(r::verifiedAs).orElse(r);
        });
        when(reads.page(eq(P), eq("tests"), any())).thenReturn(new AlmEntityPage(List.of(new AlmEntityPage.AlmEntity(
                "test", Map.of("id", List.of("57"), "vc-status", List.of("Checked_Out")), 0, "Success", "")), 1));

        WriteDto.WriteResponse r = service.apply(P, "tests", "57", "check-out", null);

        assertThat(r.outcome()).isEqualTo("UNKNOWN");
        assertThat(r.verified()).isTrue();
        assertThat(r.detail()).contains("checked out");
    }

    @Test
    @DisplayName("only requirements and tests, only known operations, only numeric ids - refused before any write")
    void refusals() {
        assertThatThrownBy(() -> service.apply(P, "defects", "5", "check-out", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.apply(P, "tests", "5", "lock", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.apply(P, "tests", "5;6", "check-out", null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(writes);
    }
}
