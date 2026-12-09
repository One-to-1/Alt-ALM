package ai.surgeone.altalm.bff.alm.write;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Each entry cites the probe that re-read the collection and found nothing committed. */
class AlmKnownRefusalsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "Duplicate Test Parameter: 'p1'",                 // probe 41
            "These requirements are already traced",          // probe 44 §2: tuple re-read, 1 row
            "Duplicate coverage",                             // probe 44 §2
            "These entities are already linked.",             // probe 44 §2 and §3 (B->A)
            "A parent item cannot be placed under one of its sub-items.", // probe 72 §5 (both trees)
    })
    @DisplayName("probe-verified refusals that committed nothing")
    void known(String title) {
        assertThat(AlmKnownRefusals.committedNothing(title)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "General Error",                                  // probe 43: intermittent, unknown
            "Invalid values in removeCoverage input FRec parameter", // probe 38: a 500 that COMMITTED
            "Cannot link a defect to itself",                 // probe 44 §3: refused, but not re-read
            "prefix These requirements are already traced",   // anchored at the start
            "",
    })
    @DisplayName("anything else stays UNKNOWN — including a refusal nobody re-read")
    void unknown(String title) {
        assertThat(AlmKnownRefusals.committedNothing(title)).isFalse();
    }
}
