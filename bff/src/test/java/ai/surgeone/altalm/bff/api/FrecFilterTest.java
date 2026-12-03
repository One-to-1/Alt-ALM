package ai.surgeone.altalm.bff.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** ALM's Frec filter text, in the exact shapes probe 62 read from the sandbox. */
class FrecFilterTest {

    @Test
    @DisplayName("a condition block yields its table, column and ALM-grammar value")
    void condition() {
        assertThat(FrecFilter.conditions(
                "[Filter]{  TableName:TESTCYCL,  ColumnName:TC_STATUS,  LogicalFilter:Blocked,  VisualFilter:Blocked,  NO_CASE:  }"))
                .containsExactly(new FrecFilter.Condition("TESTCYCL", "TC_STATUS", "Blocked"));
    }

    @Test
    @DisplayName("sort-only blocks filter nothing, and an ordering prefix is stripped from the column")
    void sortOnly() {
        String run = "[Filter]{  TableName:RUN,  ColumnName:\\00000011\\RN_EXECUTION_DATE,  SortOrder:1,  "
                + "SortDirection:1,  NO_CASE:  }  {  TableName:RUN,  ColumnName:\\00000011\\RN_EXECUTION_TIME,  "
                + "SortOrder:2,  SortDirection:1,  NO_CASE:  }  ";
        assertThat(FrecFilter.conditions(run)).isEmpty();
        assertThat(FrecFilter.conditions("[Filter]{  TableName:RUN,  ColumnName:\\00000011\\RN_STATUS,  "
                + "LogicalFilter:Passed,  NO_CASE:  }")).singleElement()
                .extracting(FrecFilter.Condition::column).isEqualTo("RN_STATUS");
        assertThat(FrecFilter.conditions("")).isEmpty();
        assertThat(FrecFilter.conditions(null)).isEmpty();
    }

    @Test
    @DisplayName("quoted and operator values come through verbatim")
    void values() {
        assertThat(FrecFilter.conditions("[Filter]{  TableName:BUG,  ColumnName:BG_STATUS,  "
                + "LogicalFilter:Not \"Closed\" And Not \"Rejected\",  NO_CASE:  }{  TableName:BUG,  "
                + "ColumnName:BG_PRIORITY,  LogicalFilter:>=3,  NO_CASE:  }"))
                .extracting(FrecFilter.Condition::logicalFilter)
                .containsExactly("Not \"Closed\" And Not \"Rejected\"", ">=3");
    }

    @Test
    @DisplayName("anything unrecognised is refused, never half-read")
    void refused() {
        assertThatThrownBy(() -> FrecFilter.conditions("{ TableName:BUG, LogicalFilter:x }"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FrecFilter.conditions("[Filter]junk{ TableName:BUG, ColumnName:A, LogicalFilter:x }"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FrecFilter.conditions("[Filter]{ TableName:BUG, LogicalFilter:x }"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FrecFilter.conditions("[Filter]{ ColumnName:A, ColumnName:B, LogicalFilter:x }"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
