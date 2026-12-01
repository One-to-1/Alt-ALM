package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.alm.metadata.AlmList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Omit, never invent. */
class FieldStrategiesTest {

    private static final AlmList SEVERITY = new AlmList(279, "Severity", List.of(
            new AlmList.AlmListItem("1-Low", "low"), new AlmList.AlmListItem("2-Medium", "medium")));
    private static final Map<Integer, AlmList> LISTS = Map.of(279, SEVERITY,
            5, new AlmList(5, "Empty", List.of()));

    @Test
    @DisplayName("a lookup value always satisfies its list")
    void lookupPermitted() {
        SplitMix64 r = new SplitMix64(1);
        for (int i = 0; i < 200; i++) {
            assertThat(SEVERITY.permits(FieldStrategies.lookup(279, LISTS, r).orElseThrow())).isTrue();
        }
    }

    @Test
    @DisplayName("listId 0, an unknown list and an empty list all OMIT the field")
    void omitted() {
        SplitMix64 r = new SplitMix64(1);
        assertThat(FieldStrategies.lookup(0, LISTS, r)).isEmpty();
        assertThat(FieldStrategies.lookup(99, LISTS, r)).isEmpty();
        assertThat(FieldStrategies.lookup(5, LISTS, r)).isEmpty();
    }

    @Test
    @DisplayName("the user drawn depends on the seed, not on the order ALM listed users in")
    void userDeterministic() {
        List<String> sorted = List.of("a", "b", "c");
        assertThat(FieldStrategies.user(sorted, new SplitMix64(9))).isEqualTo(FieldStrategies.user(sorted, new SplitMix64(9)));
        assertThatThrownBy(() -> FieldStrategies.user(List.of(), new SplitMix64(9)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a date falls within backDays before the anchor, inclusive")
    void dateWindow() {
        LocalDate anchor = LocalDate.of(2026, 1, 31);
        SplitMix64 r = new SplitMix64(3);
        for (int i = 0; i < 500; i++) {
            assertThat(FieldStrategies.date(anchor, r, 30)).isBetween(anchor.minusDays(30), anchor);
        }
        assertThat(FieldStrategies.date(anchor, r, 0)).isEqualTo(anchor);
    }
}
