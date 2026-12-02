package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Starting a manual run (P3): one instance status PUT, then the run ALM made (probes 6, 49). */
class RunServiceTest {

    static final AlmProjectRef SANDBOX = new AlmProjectRef("DOM", "PROJ");

    RecordService records;
    AlmEntityClient reads;
    RunService service;

    @BeforeEach
    void setUp() {
        records = mock(RecordService.class);
        reads = mock(AlmEntityClient.class);
        service = new RunService(records, reads);
    }

    static AlmEntityPage runs(String... ids) {
        return new AlmEntityPage(java.util.Arrays.stream(ids).map(id -> new AlmEntityPage.AlmEntity(
                "run", Map.of("id", List.of(id)), 0, "Success", "")).toList(), ids.length);
    }

    static WriteDto.WriteResponse outcome(String outcome) {
        return new WriteDto.WriteResponse(outcome, "11", false, false, null, null, List.of());
    }

    @Test
    @DisplayName("writes Not Completed to the instance once, and answers with the NEW run's id")
    void startsOneRun() {
        when(reads.page(any(), eq("runs"), any())).thenReturn(runs("25"), runs("26"));
        when(records.update(any(), eq("test-instances"), eq("11"), any(), any())).thenReturn(outcome("COMMITTED"));

        WriteDto.WriteResponse r = service.start(SANDBOX, "11");

        assertThat(r.outcome()).isEqualTo("COMMITTED");
        assertThat(r.id()).isEqualTo("26");
        verify(records).update(SANDBOX, "test-instances", "11", Map.of("status", List.of("Not Completed")), Map.of());
    }

    @Test
    @DisplayName("no NEW run (the newest is the one from before) is said, not papered over with the old id")
    void noNewRun() {
        when(reads.page(any(), eq("runs"), any())).thenReturn(runs("25"), runs("25"));
        when(records.update(any(), any(), any(), any(), any())).thenReturn(outcome("UNKNOWN"));

        WriteDto.WriteResponse r = service.start(SANDBOX, "11");

        assertThat(r.outcome()).as("the write's own outcome is kept").isEqualTo("UNKNOWN");
        assertThat(r.id()).isNull();
        assertThat(r.detail()).contains("no new run");
    }

    @Test
    @DisplayName("a refused instance write is returned as is, and nothing looks for a run")
    void refused() {
        when(reads.page(any(), eq("runs"), any())).thenReturn(runs());
        when(records.update(any(), any(), any(), any(), any())).thenReturn(outcome("REJECTED"));

        assertThat(service.start(SANDBOX, "11").outcome()).isEqualTo("REJECTED");
        verify(reads, org.mockito.Mockito.times(1)).page(any(), eq("runs"), any());
    }

    @Test
    @DisplayName("an id that is not a number is refused before anything is written")
    void badId() {
        assertThatThrownBy(() -> service.start(SANDBOX, "11;x")).isInstanceOf(IllegalArgumentException.class);
        verify(records, never()).update(any(), any(), any(), any(), any());
    }
}
