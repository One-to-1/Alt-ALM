package ai.surgeone.altalm.bff.generator.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.generator.GenEntity;
import java.security.SecureRandom;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ProvenanceNamesTest {

    @Test
    @DisplayName("names have the documented shape, and every named entity gets one")
    void shape() {
        assertThat(ProvenanceNames.name("ALTALM-GEN", "8f3a1c", GenEntity.REQUIREMENT, 14))
                .isEqualTo("ALTALM-GEN-8f3a1c-REQ-014");
        assertThat(ProvenanceNames.name("ALTALM-GEN", "8f3a1c", GenEntity.TEST, 1234))
                .isEqualTo("ALTALM-GEN-8f3a1c-TEST-1234");
        for (GenEntity e : GenEntity.values()) {
            if (e.named()) {
                assertThat(ProvenanceNames.name("ALTALM-GEN", "000000", e, 1))
                        .matches("^ALTALM-GEN-[0-9a-f]{6}-[A-Z]+-\\d{3,}$");
            }
        }
    }

    @Test
    @DisplayName("⚠️ every name is searchable — AlmQuery.filter accepts it (cleanup and resume depend on that)")
    void searchable() {
        String n = ProvenanceNames.name("ALTALM-GEN", "abcdef", GenEntity.TEST_FOLDER, 3);
        assertThat(AlmQuery.none().filter("name", n)).isNotNull();
    }

    @Test
    @DisplayName("run ids are six hex characters from SecureRandom, and differ")
    void runIds() {
        SecureRandom r = new SecureRandom();
        String a = ProvenanceNames.newRunId(r);
        assertThat(a).matches("^[0-9a-f]{6}$");
        assertThat(ProvenanceNames.newRunId(r)).isNotEqualTo(a); // 1 in 16.7M flake, acceptable
    }

    @Test
    @DisplayName("refuses what it cannot name safely")
    void refusals() {
        assertThatThrownBy(() -> ProvenanceNames.name("ALTALM-GEN", "x", GenEntity.REQ_COVERAGE, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ProvenanceNames.name("ALTALM-GEN", "x", GenEntity.TEST, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ProvenanceNames.runPrefix("ALTALM GEN", "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ProvenanceNames.runPrefix("ALTALM-GEN", "a;b"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
