package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmList;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Risk-based testing's Analyze (#18): the calculation, the policy file, and the service around them. */
class RbtAnalysisTest {

    /** The sandbox's policy as probe 12 read it: risk-only testing policy, symmetric risk matrix. */
    static final String SANDBOX_POLICY = """
            {"format":"alt-alm.rbt-policy/1","capturedAt":"2026-08-13","source":"probe 12",
             "riskCalculationMatrix":[[1,1,2],[1,2,3],[2,3,3]],
             "testingPolicyMatrix":[[1,1,1],[2,2,2],[3,3,3]],
             "testingLevelPercentage":[100,66,33,0],
             "testingEffortForFcLevel":[18,15,12],"displayedTimeUnits":"Hours"}""";

    static final RbtAnalysis.Levels LEVELS = new RbtAnalysis.Levels(List.of("A", "B", "C"), List.of("1", "2", "3"),
            List.of("1", "2", "3"), List.of("A", "B", "C"), List.of("1-Full", "2-Partial", "3-Basic", "4-None"));

    static RbtAnalysis.Input in(String id, String bi, String fp, String fc, String risk) {
        return new RbtAnalysis.Input(id, "r" + id, bi, fp, fc, risk, false, false, "", "", "");
    }

    @Nested
    @DisplayName("the calculation")
    class Calculation {

        final RbtPolicy policy = RbtPolicy.parse(SANDBOX_POLICY);

        @Test
        @DisplayName("the policy grid labels every (risk, complexity) cell, rows in the risk list's order")
        void policyGrid() {
            var g = RbtAnalysis.policyGrid(policy, LEVELS);
            assertThat(g.risk()).containsExactly("A", "B", "C");
            assertThat(g.complexity()).containsExactly("1", "2", "3");
            assertThat(g.levels()).containsExactly("1-Full", "2-Partial", "3-Basic", "4-None");
            assertThat(g.testingLevel()).containsExactly(List.of("1-Full", "1-Full", "1-Full"),
                    List.of("2-Partial", "2-Partial", "2-Partial"), List.of("3-Basic", "3-Basic", "3-Basic"));
            var asymmetric = new RbtPolicy(new int[][] {{1, 1, 2}, {1, 2, 3}, {2, 3, 3}},
                    new int[][] {{1, 2, 4}, {2, 3, 4}, {3, 4, 4}}, new int[] {100, 66, 33, 0}, new double[] {18, 15, 12},
                    "Hours", "test");
            assertThat(RbtAnalysis.policyGrid(asymmetric, LEVELS).testingLevel().get(0))
                    .as("row = risk, column = complexity").containsExactly("1-Full", "2-Partial", "4-None");
            var shortList = new RbtAnalysis.Levels(LEVELS.businessCriticality(), LEVELS.failureProbability(),
                    LEVELS.functionalComplexity(), LEVELS.risk(), List.of("1-Full", "2-Partial"));
            assertThat(RbtAnalysis.policyGrid(asymmetric, shortList).testingLevel().get(0))
                    .as("a level the list lacks is null, not guessed").containsExactly("1-Full", "2-Partial", null);
        }

        @Test
        @DisplayName("level from (risk, complexity), time = full time for the complexity x the level's percentage")
        void levelAndTime() {
            var r = RbtAnalysis.analyze(List.of(in("1", "B", "2", "2", "B")), policy, LEVELS);
            var row = r.rows().getFirst();
            assertThat(row.status()).isEqualTo(RbtAnalysis.Status.ANALYZED);
            assertThat(row.testingLevel()).isEqualTo("2-Partial");   // policy[B][2] = 2
            // 15 h x 66 % = 9.9, but ALM stores whole hours (Integer, live 2026-12-01): 10 is written
            assertThat(row.exactHours()).isEqualTo(9.9);
            assertThat(row.testingHours()).isEqualTo(10L);
            assertThat(r.requiredTestingHours()).isEqualTo(10);
        }

        @Test
        @DisplayName("ALM's own effective risk wins; only a blank one is computed from the risk matrix")
        void riskSource() {
            // effective risk C although BI A / FP 1 would compute A: ALM's value (it honours a custom risk)
            var given = RbtAnalysis.analyze(List.of(in("1", "A", "1", "1", "C")), policy, LEVELS).rows().getFirst();
            assertThat(given.risk()).isEqualTo("C");
            assertThat(given.testingLevel()).isEqualTo("3-Basic");
            // blank: matrix[C][3] = 3 -> C
            var computed = RbtAnalysis.analyze(List.of(in("2", "C", "3", "3", "")), policy, LEVELS).rows().getFirst();
            assertThat(computed.risk()).isEqualTo("C");
        }

        @Test
        @DisplayName("excluded and not-assessed requirements are reported with the reason, never counted")
        void notCounted() {
            var excluded = new RbtAnalysis.Input("1", "x", "A", "1", "1", "A", true, false, "", "", "");
            var r = RbtAnalysis.analyze(List.of(excluded, in("2", "A", "", "1", "A")), policy, LEVELS);
            assertThat(r.rows()).extracting(RbtAnalysis.Row::status)
                    .containsExactly(RbtAnalysis.Status.EXCLUDED, RbtAnalysis.Status.NOT_ASSESSED);
            assertThat(r.rows().get(1).note()).isEqualTo("No Failure Probability");
            assertThat(r.analyzed()).isZero();
            assertThat(r.requiredTestingHours()).isZero();
        }

        @Test
        @DisplayName("'Use these for the next calculation': the custom level and time replace the computed ones")
        void customResults() {
            var custom = new RbtAnalysis.Input("1", "x", "A", "1", "1", "A", false, true, "3-Basic", "4", "40");
            var row = RbtAnalysis.analyze(List.of(custom), policy, LEVELS).rows().getFirst();
            assertThat(row.custom()).isTrue();
            assertThat(row.testingLevel()).isEqualTo("3-Basic");
            assertThat(row.testingHours()).isEqualTo(4L);
            assertThat(RbtAnalysis.analyze(List.of(custom), policy, LEVELS).requiredDevelopmentHours()).isEqualTo(40);
        }

        @Test
        @DisplayName("None is zero time")
        void noneIsZero() {
            var p = RbtPolicy.parse(SANDBOX_POLICY.replace("[3,3,3]]", "[4,4,4]]"));
            var row = RbtAnalysis.analyze(List.of(in("1", "C", "3", "1", "C")), p, LEVELS).rows().getFirst();
            assertThat(row.testingLevel()).isEqualTo("4-None");
            assertThat(row.testingHours()).isZero();
            assertThat(row.exactHours()).isZero();
        }
    }

    @Nested
    @DisplayName("the policy file")
    class PolicyFile {

        @Test
        @DisplayName("a wrong format or shape is refused, not guessed at")
        void refusesBadFiles() {
            assertThatThrownBy(() -> RbtPolicy.parse("{\"format\":\"other\"}")).hasMessageContaining("not an alt-alm");
            assertThatThrownBy(() -> RbtPolicy.parse(SANDBOX_POLICY.replace("[[1,1,2],", "[")))
                    .hasMessageContaining("riskCalculationMatrix must be 3x3");
            assertThatThrownBy(() -> RbtPolicy.parse(SANDBOX_POLICY.replace("[100,66,33,0]", "[100,66,33]")))
                    .hasMessageContaining("4 entries");
            assertThatThrownBy(() -> RbtPolicy.parse(SANDBOX_POLICY.replace("[[1,1,1],", "[[1,1,5],")))
                    .hasMessageContaining("1..4");
        }

        @Test
        @DisplayName("the store finds DOMAIN__PROJECT.json, and says why when it cannot")
        void store(@TempDir Path dir) throws Exception {
            var project = new AlmProjectRef("DOM", "My Proj");
            assertThat(new RbtPolicyStore("").forProject(project)).isInstanceOf(RbtPolicyStore.Missing.class);
            assertThat(new RbtPolicyStore(dir.toString()).forProject(project))
                    .isInstanceOfSatisfying(RbtPolicyStore.Missing.class,
                            m -> assertThat(m.reason()).contains("not been exported"));
            Files.writeString(dir.resolve("DOM__My_Proj.json"), SANDBOX_POLICY);
            assertThat(new RbtPolicyStore(dir.toString()).forProject(project)).isInstanceOf(RbtPolicyStore.Found.class);
        }
    }

    @Nested
    @DisplayName("the service")
    class Service {

        final AlmProjectRef project = new AlmProjectRef("DOM", "PROJ");
        final AlmEntityClient reads = mock(AlmEntityClient.class);
        final AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
        final RecordService records = mock(RecordService.class);
        final RbtPolicyStore store = mock(RbtPolicyStore.class);
        final RbtService service = new RbtService(reads, metadata, records, store);

        static AlmEntityPage.AlmEntity req(String id, String parent, String type, String... kv) {
            Map<String, List<String>> f = new LinkedHashMap<>();
            f.put("id", List.of(id));
            f.put("name", List.of("r" + id));
            f.put("parent-id", List.of(parent));
            f.put("type-id", List.of(type));
            for (int i = 0; i < kv.length; i += 2) {
                f.put(kv[i], List.of(kv[i + 1]));
            }
            return new AlmEntityPage.AlmEntity("requirement", f, 0, "Success", "");
        }

        void rig(List<AlmEntityPage.AlmEntity> rows) {
            when(metadata.types(any(), eq("requirement"))).thenReturn(List.of(
                    new AlmEntityType("1", "Folder", Optional.empty(), "2"),
                    new AlmEntityType("3", "Functional", Optional.empty(), "1")));
            when(reads.pageAll(any(), eq("requirements"), any(), anyInt())).thenReturn(rows);
            when(store.forProject(any())).thenReturn(new RbtPolicyStore.Found(RbtPolicy.parse(SANDBOX_POLICY)));
            when(metadata.fields(any(), eq("requirement"))).thenReturn(List.of(
                    list(RbtService.BI, 345), list(RbtService.FP, 349), list(RbtService.FC, 220),
                    list(RbtService.RISK, 251), list(RbtService.LEVEL, 204)));
            when(metadata.list(any(), anyInt())).thenAnswer(inv -> Optional.of(new AlmList(inv.getArgument(1), "l",
                    switch ((int) inv.getArgument(1)) {
                        case 345, 251 -> items("A", "B", "C");
                        case 204 -> items("1-Full", "2-Partial", "3-Basic", "4-None");
                        default -> items("1", "2", "3");
                    })));
        }

        static FieldDescriptor list(String name, int listId) {
            return new FieldDescriptor(name, "RQ_" + name, AlmFieldType.LOOKUP_LIST, name, false, true, true, false, false,
                    true, true, false, listId, 0);
        }

        static List<AlmList.AlmListItem> items(String... v) {
            return java.util.Arrays.stream(v).map(x -> new AlmList.AlmListItem(x, x)).toList();
        }

        @Test
        @DisplayName("walks every assessment requirement below, through nested folders, and writes only analyzed ones")
        void appliesToDescendants() {
            rig(List.of(
                    req("10", "0", "1"),                                                         // the analysis req
                    req("11", "10", "3", RbtService.BI, "B", RbtService.FP, "2", RbtService.FC, "2", RbtService.RISK, "B"),
                    req("12", "10", "1"),                                                        // nested folder
                    req("13", "12", "3", RbtService.BI, "A", RbtService.FP, "1", RbtService.FC, "1", RbtService.RISK, "A"),
                    req("14", "12", "3"),                                                        // not assessed
                    req("99", "0", "3", RbtService.BI, "A", RbtService.FP, "1", RbtService.FC, "1")));  // not below
            when(records.update(any(), any(), any(), any(), any()))
                    .thenReturn(new WriteDto.WriteResponse("COMMITTED", null, false, false, null, null, null));

            var result = service.apply(project, "10");

            assertThat(result.analysis().result().rows()).extracting(RbtAnalysis.Row::id).containsExactly("11", "13", "14");
            assertThat(result.writes()).extracting(RbtService.Applied::id).containsExactly("11", "13", "10");
            verify(records).update(eq(project), eq("requirements"), eq("11"), eq(Map.of(
                    RbtService.LEVEL, List.of("2-Partial"), RbtService.HOURS, List.of("10"),
                    RbtService.DATE, List.of(java.time.LocalDate.now().toString()),
                    RbtService.BASED_ON, List.of("10"))), eq(Map.of()));
            verify(records, never()).update(any(), any(), eq("14"), any(), any());
            verify(records, never()).update(any(), any(), eq("99"), any(), any());
        }

        @Test
        @DisplayName("refuses an assessment requirement, and one carrying its own analysis settings - writing nothing")
        void refusals() {
            rig(List.of(req("10", "0", "1", RbtService.SETUP, "<html><body>settings</body></html>"),
                    req("11", "10", "3")));
            assertThat(service.apply(project, "11").analysis().unavailableReason())
                    .contains("Only an analysis requirement").contains("Folder");
            assertThat(service.apply(project, "10").analysis().unavailableReason()).contains("own analysis settings");
            verify(records, never()).update(any(), any(), any(), any(), any());
            assertThat(RbtService.hasText("<html><body> </body></html>")).isFalse();
        }

        @Test
        @DisplayName("each requirement type's kind, for the Risk panel: analysis / assessment / none")
        void kinds() {
            when(metadata.types(any(), eq("requirement"))).thenReturn(List.of(
                    new AlmEntityType("0", "Undefined", Optional.empty(), "0"),
                    new AlmEntityType("1", "Folder", Optional.empty(), "2"),
                    new AlmEntityType("3", "Functional", Optional.empty(), "1")));
            assertThat(service.kinds(project)).containsExactly(Map.entry("0", "none"),
                    Map.entry("1", "analysis"), Map.entry("3", "assessment"));
        }

        @Test
        @DisplayName("with no exported policy, says so instead of using anyone's defaults")
        void noPolicy() {
            rig(List.of(req("10", "0", "1")));
            when(store.forProject(any())).thenReturn(new RbtPolicyStore.Missing("not been exported"));
            assertThat(service.preview(project, "10").unavailableReason()).isEqualTo("not been exported");
        }
    }
}
