package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** What {@link ParameterService} sends to create a test parameter, and what it refuses. */
class ParameterServiceTest {

    private static final AlmProjectRef PROJECT = new AlmProjectRef("D", "SANDBOX");

    private final RecordService records = mock(RecordService.class);
    private final ParameterService service = new ParameterService(records);

    @SuppressWarnings("unchecked")
    private ArgumentCaptor<Map<String, List<String>>> fieldsCaptor() {
        return ArgumentCaptor.forClass(Map.class);
    }

    @SuppressWarnings("unchecked")
    private ArgumentCaptor<Map<String, String>> identityCaptor() {
        return ArgumentCaptor.forClass(Map.class);
    }

    @Test
    @DisplayName("sends parent-id, the name, and ref-count 0 — the field metadata calls optional")
    void bodyCarriesRefCount() {
        service.create(PROJECT, "22", "  browser  ", null, null);

        var fields = fieldsCaptor();
        var identity = identityCaptor();
        verify(records).create(eq(PROJECT), eq("test-parameters"), fields.capture(),
                identity.capture());
        assertThat(fields.getValue()).containsExactly(
                entry("parent-id", List.of("22")),
                entry("name", List.of("browser")),
                entry("ref-count", List.of("0")));
        // Unique per test (probe 41), so the pair selects the one row a 5xx may have committed.
        assertThat(identity.getValue()).containsExactly(
                entry("parent-id", "22"), entry("name", "browser"));
    }

    @Test
    @DisplayName("plain text in the memo fields is escaped, and line breaks survive as <br>")
    void memoFieldsAreEscaped() {
        service.create(PROJECT, "22", "p", "first\nsecond", "a<b & \"c\"");

        var fields = fieldsCaptor();
        verify(records).create(eq(PROJECT), eq("test-parameters"), fields.capture(), any());
        assertThat(fields.getValue().get("description")).containsExactly("first<br>second");
        assertThat(fields.getValue().get("default-value"))
                .containsExactly("a&lt;b &amp; &quot;c&quot;");
    }

    @Test
    @DisplayName("blank optional fields are left out rather than sent empty")
    void blanksAreOmitted() {
        service.create(PROJECT, "22", "p", "  ", "");

        var fields = fieldsCaptor();
        verify(records).create(eq(PROJECT), eq("test-parameters"), fields.capture(), any());
        assertThat(fields.getValue()).doesNotContainKeys("description", "default-value");
    }

    @Test
    @DisplayName("refuses a missing name or a test id that is not an id, before anything is sent")
    void refusesBadInput() {
        assertThatThrownBy(() -> service.create(PROJECT, "22", "   ", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("name is required");
        assertThatThrownBy(() -> service.create(PROJECT, "22]}", "p", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("test id");
        assertThatThrownBy(() -> service.create(PROJECT, null, "p", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(records);
    }

    // --- editing in place --------------------------------------------------------------------

    @Test
    @DisplayName("an edit sends only the fields given, as plain text made HTML, with the caller's baseline")
    void editSendsOnlyGivenFields() {
        when(records.currentValue(PROJECT, "test-parameters", "11", "parent-id")).thenReturn(List.of("22"));
        Map<String, List<String>> baseline = Map.of("default-value", List.of("<html><body>old</body></html>"));

        service.update(PROJECT, "22", "11", null, null, " a<b ", baseline);

        var fields = fieldsCaptor();
        verify(records).update(eq(PROJECT), eq("test-parameters"), eq("11"), fields.capture(), eq(baseline));
        assertThat(fields.getValue()).containsExactly(entry("default-value", List.of("a&lt;b")));
    }

    @Test
    @DisplayName("a rename is trimmed; a blank description or default value clears it")
    void renameAndClear() {
        when(records.currentValue(PROJECT, "test-parameters", "11", "parent-id")).thenReturn(List.of("22"));

        service.update(PROJECT, "22", "11", "  browser2 ", "", "  ", null);

        var fields = fieldsCaptor();
        verify(records).update(eq(PROJECT), eq("test-parameters"), eq("11"), fields.capture(), any());
        assertThat(fields.getValue()).containsExactly(
                entry("name", List.of("browser2")),
                entry("description", List.of("")),
                entry("default-value", List.of("")));
    }

    @Test
    @DisplayName("refuses editing a parameter through a test it does not belong to, and writes nothing")
    void refusesForeignParameter() {
        when(records.currentValue(PROJECT, "test-parameters", "11", "parent-id")).thenReturn(List.of("99"));

        assertThatThrownBy(() -> service.update(PROJECT, "22", "11", "x", null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not belong to test 22");
        verify(records, never()).update(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("refuses a blank name, an empty edit, and non-id ids before reading anything")
    void refusesBadEdits() {
        assertThatThrownBy(() -> service.update(PROJECT, "22", "11", "  ", null, null, null))
                .hasMessageContaining("cannot be blank");
        assertThatThrownBy(() -> service.update(PROJECT, "22", "11", null, null, null, null))
                .hasMessageContaining("nothing to change");
        assertThatThrownBy(() -> service.update(PROJECT, "22", "11]}", "x", null, null, null))
                .hasMessageContaining("parameter id");
        assertThatThrownBy(() -> service.update(PROJECT, "x", "11", "x", null, null, null))
                .hasMessageContaining("test id");
        verifyNoInteractions(records);
    }
}
