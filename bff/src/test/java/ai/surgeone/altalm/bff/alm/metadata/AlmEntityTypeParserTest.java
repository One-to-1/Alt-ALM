package ai.surgeone.altalm.bff.alm.metadata;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AlmEntityTypeParser}'s {@code has-direct-coverage} flag, against the captured payload.
 *
 * <p>The record generator (P4a S2) decides which requirements may carry test coverage from this
 * flag, so the expected values are the fixture's, transcribed per id — not a rule like "folders
 * cannot be covered", which is what a hand-built expectation would encode. {@code Business} (id 4)
 * is the case that rule would get wrong: it is a leaf subtype, and it is {@code N}.
 */
class AlmEntityTypeParserTest {

    private static Map<String, AlmEntityType> requirementTypes() throws IOException {
        return AlmEntityTypeParser.parse(Files.readString(
                        Path.of("..", "tests", "fixtures", "customization-requirement-types.txt")))
                .stream()
                .collect(Collectors.toMap(AlmEntityType::id, Function.identity()));
    }

    @Test
    @DisplayName("has-direct-coverage is Y for ids 0, 3, 5, 6, 66 and N for 1, 2, 4 — as captured")
    void directCoverageMatchesTheFixture() throws IOException {
        Map<String, AlmEntityType> types = requirementTypes();

        assertThat(types).containsOnlyKeys("0", "1", "2", "3", "4", "5", "6", "66");
        for (String id : List.of("0", "3", "5", "6", "66")) {
            assertThat(types.get(id).hasDirectCoverage()).as("type %s", id).contains(true);
        }
        for (String id : List.of("1", "2", "4")) {
            assertThat(types.get(id).hasDirectCoverage()).as("type %s", id).contains(false);
        }
    }

    @Test
    @DisplayName("risk-analysis-type: Folder and Group are analysis (2), the record types assessment (1), Undefined 0")
    void riskAnalysisTypeMatchesTheFixture() throws IOException {
        Map<String, AlmEntityType> types = requirementTypes();
        assertThat(types.get("1").riskAnalysisType()).isEqualTo(AlmEntityType.RISK_ANALYSIS);
        assertThat(types.get("2").riskAnalysisType()).isEqualTo(AlmEntityType.RISK_ANALYSIS);
        for (String id : List.of("3", "4", "5", "6", "66")) {
            assertThat(types.get(id).riskAnalysisType()).as(id).isEqualTo(AlmEntityType.RISK_ASSESSMENT);
        }
        assertThat(types.get("0").riskAnalysisType()).isEqualTo("0");
    }

    @Test
    @DisplayName("id and name still parse alongside the flag")
    void idAndNameUnchanged() throws IOException {
        AlmEntityType folder = requirementTypes().get("1");

        assertThat(folder.name()).isEqualTo("Folder");
    }

    @Test
    @DisplayName("an absent, null or unrecognised flag is EMPTY — never a guess in either direction")
    void unknownFlagIsEmpty() {
        List<AlmEntityType> types = AlmEntityTypeParser.parse("""
                {"types":[
                  {"id":"1","name":"NoFlag"},
                  {"id":"2","name":"NullFlag","has-direct-coverage":null},
                  {"id":"3","name":"OddFlag","has-direct-coverage":"y"},
                  {"id":"4","name":"NumberFlag","has-direct-coverage":1}
                ]}""");

        assertThat(types).hasSize(4)
                .allSatisfy(t -> assertThat(t.hasDirectCoverage()).isEmpty());
    }

    @Test
    @DisplayName("the two-argument constructor means 'unknown', and null normalises to empty")
    void legacyConstructorIsUnknown() {
        assertThat(new AlmEntityType("1", "Folder").hasDirectCoverage()).isEmpty();
        assertThat(new AlmEntityType("1", "Folder", null).hasDirectCoverage())
                .isEqualTo(Optional.empty());
    }

    @Test
    @DisplayName("⚠️ test's nested {\"types\":{\"type\":[...]}} shape parses — it used to read as 'no subtypes' (probe 42)")
    void nestedTypeShape() {
        // The shape probe 42 saw for customization/entities/test/types (18 entries; three kept here).
        String json = "{\"types\":{\"type\":["
                + "{\"id\":\"MANUAL\",\"name\":\"MANUAL\",\"Fields\":null},"
                + "{\"id\":\"QUICKTEST_TEST\",\"name\":\"QUICKTEST_TEST\",\"Fields\":null},"
                + "{\"id\":\"DB-TEST\",\"name\":\"VuGen-Script\",\"Fields\":null}]}}";

        List<AlmEntityType> types = AlmEntityTypeParser.parse(json);

        assertThat(types).extracting(AlmEntityType::id).containsExactly("MANUAL", "QUICKTEST_TEST", "DB-TEST");
        assertThat(types.get(2).name()).as("id and name differ for some types").isEqualTo("VuGen-Script");
        assertThat(types.get(0).hasDirectCoverage()).isEmpty();
    }
}
