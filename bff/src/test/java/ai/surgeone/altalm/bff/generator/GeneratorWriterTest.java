package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import ai.surgeone.altalm.bff.api.LinkService;
import ai.surgeone.altalm.bff.api.RecordService;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.api.WriteDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link GeneratorWriter}: the only generator class that can reach a write, and the place a write's
 * result becomes a {@link RowOutcome} the executor can act on. Mockito services, no ALM.
 */
class GeneratorWriterTest {

    private static final AlmProjectRef SANDBOX = new AlmProjectRef("DOMAINX", "SANDBOXPROJ");
    private static final String NAME = "ALTALM-GEN-abc123-REQ-001";

    private final RecordService records = mock(RecordService.class);
    private final LinkService links = mock(LinkService.class);
    private final GeneratorGate gate = GeneratorFixtures.gate(
            GeneratorFixtures.executingProperties(Path.of("unused")), SANDBOX);
    private final GeneratorWriter writer = new GeneratorWriter(gate, records, links);
    private final WritePermit permit = gate.permit(SANDBOX, "d", preview("abc123", "d"));

    private static DryRunPreview preview(String runId, String digest) {
        return new DryRunPreview(runId, "42", digest, null, new TreeMap<>(), List.of(), Map.of(),
                List.of(), 0, List.of());
    }

    private static Map<String, List<String>> body() {
        return Map.of("name", List.of(NAME), "parent-id", List.of("0"), "type-id", List.of("3"));
    }

    private static Map<String, String> identity() {
        return Map.of("name", NAME, "parent-id", "0");
    }

    private static WriteDto.WriteResponse response(String outcome, String id, boolean verified) {
        return new WriteDto.WriteResponse(outcome, id, verified, false, "", "detail", List.of());
    }

    private RowOutcome createAnswering(WriteDto.WriteResponse r) {
        when(records.create(any(), anyString(), anyMap(), anyMap())).thenReturn(r);
        return writer.create(permit, GenEntity.REQUIREMENT, body(), identity());
    }

    private RowOutcome createThrowing(RuntimeException e) {
        doThrow(e).when(records).create(any(), anyString(), anyMap(), anyMap());
        return writer.create(permit, GenEntity.REQUIREMENT, body(), identity());
    }

    private static TabDto.Link coverage() {
        return new TabDto.Link("requirement-coverages", "requirement-id", "test-id",
                Map.of("entity-type", "test"));
    }

    @Nested
    @DisplayName("the permit is re-checked on every call")
    class Gate {

        @Test
        @DisplayName("⚠️ a project un-enrolled since the permit was minted: nothing is called")
        void unenrolledSincePermit() {
            GeneratorProperties props = GeneratorFixtures.executingProperties(Path.of("unused"));
            // A gate whose policy no longer enrols the permit's project.
            GeneratorWriter later = new GeneratorWriter(
                    GeneratorFixtures.gate(props, new AlmProjectRef("ELSE", "WHERE")), records, links);

            RowOutcome created = later.create(permit, GenEntity.REQUIREMENT, body(), identity());
            RowOutcome linked = later.link(permit, coverage(), GenEntity.REQUIREMENT, "1",
                    GenEntity.TEST, "2");
            GeneratorWriter.Lookup found = later.find(permit, GenEntity.REQUIREMENT, identity());

            assertThat(created.kind()).isEqualTo(RowOutcome.Kind.NOT_SENT);
            assertThat(created.detail()).startsWith("NOT_ENROLLED");
            assertThat(linked.kind()).isEqualTo(RowOutcome.Kind.NOT_SENT);
            assertThat(found.state()).isEqualTo(GeneratorWriter.Lookup.State.FAILED);
            verifyNoInteractions(records, links);
        }

        @Test
        @DisplayName("S7: createValue takes only a value row, and a value row cannot go through create or as a link")
        void valueRowPath() {
            Map<String, String> spIdentity = Map.of("parent-id", "5", "used-by-owner-id", "6",
                    "used-by-owner-type", "design-step");
            assertThatThrownBy(() -> writer.createValue(permit, GenEntity.REQUIREMENT, body(), spIdentity))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> writer.createValue(permit, GenEntity.STEP_PARAMETER, body(), Map.of()))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> writer.create(permit, GenEntity.STEP_PARAMETER, body(), identity()))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("createValue");
            TabDto.Link forged = new TabDto.Link("step-parameters", "parent-id", "used-by-owner-id", Map.of());
            assertThatThrownBy(() -> writer.link(permit, forged, GenEntity.TEST_PARAMETER, "5",
                    GenEntity.DESIGN_STEP, "6")).isInstanceOf(IllegalStateException.class);
            verifyNoInteractions(records, links);
        }

        @Test
        @DisplayName("P4b: an instance goes through InstanceService (derived subtype), gated, and settles")
        void instanceCreates() {
            ai.surgeone.altalm.bff.api.InstanceService instances = mock(ai.surgeone.altalm.bff.api.InstanceService.class);
            GeneratorWriter labWriter = new GeneratorWriter(gate, records, links, instances);
            when(instances.add(SANDBOX, "501", "44", "MANUAL")).thenReturn(response("COMMITTED", "13", false));
            RowOutcome out = labWriter.createInstance(permit, "501", "44", "MANUAL");
            assertThat(out.kind()).isEqualTo(RowOutcome.Kind.COMMITTED);
            assertThat(out.id()).isEqualTo("13");
            assertThat(writer.createInstance(permit, "501", "44", null).kind())
                    .as("a writer without Test Lab support settles the row (review #15) instead of crashing the run")
                    .isNotEqualTo(RowOutcome.Kind.COMMITTED);
            verifyNoInteractions(records, links);
        }

        @Test
        @DisplayName("P4b S2: a run is STARTED on its instance, then its verdict goes to the RUN - never the instance")
        void runStartsThenTakesItsVerdict() {
            ai.surgeone.altalm.bff.api.RunService runs = mock(ai.surgeone.altalm.bff.api.RunService.class);
            GeneratorWriter runWriter = new GeneratorWriter(gate, records, links, null, runs);
            when(runs.start(SANDBOX, "14")).thenReturn(response("COMMITTED", "40", false));
            when(records.update(eq(SANDBOX), eq("runs"), eq("40"), anyMap(), anyMap()))
                    .thenReturn(response("COMMITTED", "40", false));

            RowOutcome out = runWriter.startRun(permit, "14", "Failed");

            assertThat(out.kind()).isEqualTo(RowOutcome.Kind.COMMITTED);
            assertThat(out.id()).isEqualTo("40");
            org.mockito.Mockito.verify(records).update(SANDBOX, "runs", "40", Map.of("status", List.of("Failed")), Map.of());
            org.mockito.Mockito.verify(records, org.mockito.Mockito.never())
                    .update(any(), eq("test-instances"), anyString(), anyMap(), anyMap());
        }

        @Test
        @DisplayName("P4b S2: a Not Completed verdict is the start's own status - one write, no second")
        void notCompletedIsOneWrite() {
            ai.surgeone.altalm.bff.api.RunService runs = mock(ai.surgeone.altalm.bff.api.RunService.class);
            GeneratorWriter runWriter = new GeneratorWriter(gate, records, links, null, runs);
            when(runs.start(SANDBOX, "14")).thenReturn(response("COMMITTED", "40", false));

            assertThat(runWriter.startRun(permit, "14", "Not Completed").settled()).isTrue();
            verifyNoInteractions(records);
        }

        @Test
        @DisplayName("P4b S2: a verdict that did not store halts WITH the run's id; no run at all halts without one")
        void verdictFailureHalts() {
            ai.surgeone.altalm.bff.api.RunService runs = mock(ai.surgeone.altalm.bff.api.RunService.class);
            GeneratorWriter runWriter = new GeneratorWriter(gate, records, links, null, runs);
            when(runs.start(SANDBOX, "14")).thenReturn(response("COMMITTED", "40", false));
            when(records.update(eq(SANDBOX), eq("runs"), eq("40"), anyMap(), anyMap()))
                    .thenReturn(response("UNKNOWN", null, false));
            RowOutcome out = runWriter.startRun(permit, "14", "Passed");
            assertThat(out.settled()).isFalse();
            assertThat(out.id()).isEqualTo("40");
            assertThat(out.detail()).contains("verdict was not stored");

            when(runs.start(SANDBOX, "15")).thenReturn(response("UNKNOWN", null, false));
            assertThat(runWriter.startRun(permit, "15", "Passed").settled()).isFalse();
            assertThat(writer.startRun(permit, "14", "Passed").settled())
                    .as("a writer without run support settles the row as a failure, never crashes").isFalse();
        }

        @Test
        @DisplayName("P4b S2: a run is found by its instance through RunService - one is FOUND, two are AMBIGUOUS")
        void runLookup() {
            ai.surgeone.altalm.bff.api.RunService runs = mock(ai.surgeone.altalm.bff.api.RunService.class);
            GeneratorWriter runWriter = new GeneratorWriter(gate, records, links, null, runs);
            when(runs.runsOf(SANDBOX, "14")).thenReturn(List.of("40"));
            when(runs.runsOf(SANDBOX, "15")).thenReturn(List.of("41", "42"));
            when(runs.runsOf(SANDBOX, "16")).thenReturn(List.of());
            assertThat(runWriter.find(permit, GenEntity.RUN, Map.of("testcycl-id", "14")).id()).isEqualTo("40");
            assertThat(runWriter.find(permit, GenEntity.RUN, Map.of("testcycl-id", "15")).state())
                    .isEqualTo(GeneratorWriter.Lookup.State.AMBIGUOUS);
            assertThat(runWriter.find(permit, GenEntity.RUN, Map.of("testcycl-id", "16")).state())
                    .isEqualTo(GeneratorWriter.Lookup.State.ABSENT);
            verifyNoInteractions(records);
        }

        @Test
        @DisplayName("S7: a value row is created through the record path with its identity, and settles")
        void valueRowCreates() {
            Map<String, List<String>> sp = new java.util.LinkedHashMap<>();
            sp.put("used-by-owner-id", List.of("6"));
            sp.put("parent-id", List.of("5"));
            sp.put("used-by-owner-type", List.of("design-step"));
            sp.put("actual-value", List.of("<html><body><p>v</p></body></html>"));
            Map<String, String> spIdentity = Map.of("parent-id", "5", "used-by-owner-id", "6",
                    "used-by-owner-type", "design-step");
            when(records.create(any(), anyString(), anyMap(), anyMap())).thenReturn(response("COMMITTED", "77", false));
            RowOutcome out = writer.createValue(permit, GenEntity.STEP_PARAMETER, sp, spIdentity);
            assertThat(out.kind()).isEqualTo(RowOutcome.Kind.COMMITTED);
            assertThat(out.id()).isEqualTo("77");
            org.mockito.Mockito.verify(records).create(SANDBOX, "step-parameters", sp, spIdentity);
        }

        @Test
        @DisplayName("execution switched off since: NOT_SENT, nothing called")
        void executeSwitchedOff() {
            GeneratorProperties off = GeneratorFixtures.executingProperties(Path.of("unused"));
            off.setExecuteEnabled(false);
            GeneratorWriter later = new GeneratorWriter(GeneratorFixtures.gate(off, SANDBOX), records, links);

            assertThat(later.create(permit, GenEntity.REQUIREMENT, body(), identity()).kind())
                    .isEqualTo(RowOutcome.Kind.NOT_SENT);
            verifyNoInteractions(records, links);
        }
    }

    @Nested
    @DisplayName("caller bugs throw before any call")
    class CallerBugs {

        @Test
        @DisplayName("an empty identity")
        void emptyIdentity() {
            assertThatThrownBy(() -> writer.create(permit, GenEntity.REQUIREMENT, body(), Map.of()))
                    .isInstanceOf(IllegalStateException.class);
            verifyNoInteractions(records, links);
        }

        @Test
        @DisplayName("a link entity through create, and a named collection as a link shape")
        void wrongPath() {
            assertThatThrownBy(() -> writer.create(permit, GenEntity.REQ_COVERAGE, body(), identity()))
                    .isInstanceOf(IllegalStateException.class);
            TabDto.Link forged = new TabDto.Link("tests", "parent-id", "id", Map.of());
            assertThatThrownBy(() -> writer.link(permit, forged, GenEntity.TEST_FOLDER, "1", GenEntity.TEST, "2"))
                    .isInstanceOf(IllegalStateException.class);
            verifyNoInteractions(records, links);
        }

        @Test
        @DisplayName("⚠️ a name without this run's provenance prefix")
        void noProvenance() {
            Map<String, List<String>> stranger = Map.of("name", List.of("Login works"), "parent-id", List.of("0"));
            Map<String, List<String>> otherRun = Map.of("name", List.of("ALTALM-GEN-ffffff-REQ-001"),
                    "parent-id", List.of("0"));
            assertThatThrownBy(() -> writer.create(permit, GenEntity.REQUIREMENT, stranger, identity()))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> writer.create(permit, GenEntity.REQUIREMENT, otherRun, identity()))
                    .isInstanceOf(IllegalStateException.class);
            verifyNoInteractions(records, links);
        }
    }

    @Nested
    @DisplayName("write responses → row outcomes")
    class Responses {

        @Test
        @DisplayName("COMMITTED with an id settles")
        void committed() {
            RowOutcome o = createAnswering(response("COMMITTED", "1001", false));
            assertThat(o.kind()).isEqualTo(RowOutcome.Kind.COMMITTED);
            assertThat(o.id()).isEqualTo("1001");
            assertThat(o.settled()).isTrue();
            assertThat(o.requests()).isEqualTo(1);
            verify(records).create(eq(SANDBOX), eq("requirements"), eq(body()), eq(identity()));
        }

        @Test
        @DisplayName("⚠️ COMMITTED without an id does NOT settle — no child could point at it")
        void committedWithoutId() {
            RowOutcome o = createAnswering(response("COMMITTED", null, false));
            assertThat(o.kind()).isEqualTo(RowOutcome.Kind.UNRESOLVED_UNKNOWN);
            assertThat(o.settled()).isFalse();
        }

        @Test
        @DisplayName("UNKNOWN verified with an id → VERIFIED_UNKNOWN, settled, outcome still 'UNKNOWN'")
        void verifiedUnknown() {
            RowOutcome o = createAnswering(response("UNKNOWN", "1001", true));
            assertThat(o.kind()).isEqualTo(RowOutcome.Kind.VERIFIED_UNKNOWN);
            assertThat(o.outcome()).isEqualTo("UNKNOWN");
            assertThat(o.settled()).isTrue();
            assertThat(o.requests()).isEqualTo(2);
        }

        @Test
        @DisplayName("UNKNOWN without an id halts; REJECTED halts")
        void unresolvedAndRejected() {
            assertThat(createAnswering(response("UNKNOWN", null, false)).kind())
                    .isEqualTo(RowOutcome.Kind.UNRESOLVED_UNKNOWN);
            RowOutcome rejected = createAnswering(response("REJECTED", null, false));
            assertThat(rejected.kind()).isEqualTo(RowOutcome.Kind.REJECTED);
            assertThat(rejected.settled()).isFalse();
        }

        @Test
        @DisplayName("⚠️ ALM's text keeps its meaning but loses the project's real name")
        void detailIsMasked() {
            RowOutcome o = createAnswering(new WriteDto.WriteResponse("REJECTED", null, false, false,
                    "qccore.x", "No access to sandboxproj in DomainX", List.of()));
            assertThat(o.detail()).doesNotContainIgnoringCase("sandboxproj").doesNotContainIgnoringCase("domainx")
                    .contains(SANDBOX.pseudonym()).startsWith("No access to");
        }
    }

    @Nested
    @DisplayName("exceptions → row outcomes")
    class Exceptions {

        @Test
        @DisplayName("NOT_SENT for exactly the three refusals known to fire before any I/O")
        void beforeIo() {
            assertThat(createThrowing(new AlmWriteValidator.RejectedException(List.of(
                    new AlmWriteValidator.Problem("name", "too-long", "x")))).kind())
                    .isEqualTo(RowOutcome.Kind.NOT_SENT);
            assertThat(createThrowing(new AlmAccessPolicy.AccessDeniedException("no")).kind())
                    .isEqualTo(RowOutcome.Kind.NOT_SENT);
            assertThat(createThrowing(new GeneratorRefusedException(Refusal.Code.NOT_ENROLLED, "x")).kind())
                    .isEqualTo(RowOutcome.Kind.NOT_SENT);
        }

        @Test
        @DisplayName("⚠️ anything else — IllegalArgument, ReadFailed — is MAY_HAVE_COMMITTED, never NOT_SENT")
        void conservative() {
            assertThat(createThrowing(new IllegalArgumentException("x")).kind())
                    .isEqualTo(RowOutcome.Kind.MAY_HAVE_COMMITTED);
            assertThat(createThrowing(new AlmReadRetry.ReadFailedException("x", 503, null)).kind())
                    .isEqualTo(RowOutcome.Kind.MAY_HAVE_COMMITTED);
            assertThat(createThrowing(new IllegalStateException("x")).settled()).isFalse();
        }

        @Test
        @DisplayName("⚠️ an exception's message never reaches the detail — it may carry the request URL")
        void messageNotForwarded() {
            RowOutcome o = createThrowing(new IllegalStateException(
                    "GET https://host/qcbin/rest/domains/DOMAINX/projects/SANDBOXPROJ/requirements failed"));
            assertThat(o.detail()).doesNotContain("SANDBOXPROJ").doesNotContain("DOMAINX")
                    .contains("IllegalStateException");
        }
    }

    @Nested
    @DisplayName("links")
    class Links {

        @Test
        @DisplayName("coverage UNKNOWN+verified+id (probes 38/39) settles as VERIFIED_UNKNOWN")
        void coverageSettles() {
            when(links.linkWith(any(), any(), anyString(), anyString(), anyBoolean()))
                    .thenReturn(response("UNKNOWN", "501", true));

            RowOutcome o = writer.link(permit, coverage(), GenEntity.REQUIREMENT, "1001", GenEntity.TEST, "1001");

            assertThat(o.kind()).isEqualTo(RowOutcome.Kind.VERIFIED_UNKNOWN);
            assertThat(o.outcome()).isEqualTo("UNKNOWN");
            assertThat(o.settled()).isTrue();
            // Requirement 1001 and test 1001 are different records: not refused as a self-link.
            verify(links).linkWith(SANDBOX, coverage(), "1001", "1001", false);
        }

        @Test
        @DisplayName("ends in the same collection are flagged so equal ids are refused as a self-link")
        void sameCollection() {
            when(links.linkWith(any(), any(), anyString(), anyString(), anyBoolean()))
                    .thenReturn(response("COMMITTED", "9", false));
            writer.link(permit, coverage(), GenEntity.REQUIREMENT, "1", GenEntity.REQUIREMENT, "2");
            verify(links).linkWith(SANDBOX, coverage(), "1", "2", true);
        }
    }

    @Nested
    @DisplayName("find keeps none, one, several and could-not-ask apart")
    class Find {

        @Test
        @DisplayName("0 → ABSENT, 1 → FOUND, 2 → AMBIGUOUS")
        void states() {
            when(records.findByIdentity(any(), anyString(), anyMap())).thenReturn(List.of());
            assertThat(writer.find(permit, GenEntity.REQUIREMENT, identity()).state())
                    .isEqualTo(GeneratorWriter.Lookup.State.ABSENT);

            when(records.findByIdentity(any(), anyString(), anyMap())).thenReturn(List.of("1001"));
            GeneratorWriter.Lookup one = writer.find(permit, GenEntity.REQUIREMENT, identity());
            assertThat(one.state()).isEqualTo(GeneratorWriter.Lookup.State.FOUND);
            assertThat(one.id()).isEqualTo("1001");

            when(records.findByIdentity(any(), anyString(), anyMap())).thenReturn(List.of("1001", "1002"));
            assertThat(writer.find(permit, GenEntity.REQUIREMENT, identity()).state())
                    .isEqualTo(GeneratorWriter.Lookup.State.AMBIGUOUS);
        }

        @Test
        @DisplayName("⚠️ a read that fails is FAILED, never ABSENT")
        void failedIsNotAbsent() {
            when(records.findByIdentity(any(), anyString(), anyMap()))
                    .thenThrow(new AlmReadRetry.ReadFailedException("GET .../SANDBOXPROJ/...", 500, null));
            GeneratorWriter.Lookup l = writer.find(permit, GenEntity.REQUIREMENT, identity());
            assertThat(l.state()).isEqualTo(GeneratorWriter.Lookup.State.FAILED);
            assertThat(l.detail()).contains("500").doesNotContain("SANDBOXPROJ");

            doThrow(new UnsupportedOperationException("grammar"))
                    .when(records).findByIdentity(any(), anyString(), anyMap());
            assertThat(writer.find(permit, GenEntity.REQUIREMENT, identity()).state())
                    .isEqualTo(GeneratorWriter.Lookup.State.FAILED);
        }
    }
}
