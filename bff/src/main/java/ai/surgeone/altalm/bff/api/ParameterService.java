package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Adding and editing a test's parameters — the writes on the Parameters tab that are not ordinary rows.
 *
 * <p>Deleting a parameter is a plain {@code DELETE} on {@code test-parameters/{id}} through
 * {@link RecordService} like any other row. Creating and editing one take <em>plain text</em> for two
 * memo fields, which needs a body the SPA should not have to know how to build — that is what this
 * class is for.
 *
 * <h2>What ALM needs, from probes 9 and 41</h2>
 *
 * <ul>
 *   <li><strong>{@code ref-count} must be sent</strong>, as {@code 0}. Metadata calls it read-only
 *       and optional; omitting it is an opaque 500 naming {@code TP_REF_COUNT} (probe 9, reproduced
 *       in probe 41). The generic retry would recover, but sending it is cheaper than a failed
 *       request and says what is actually going on.
 *   <li><strong>The owning test is {@code parent-id}</strong> — the flat {@code POST test-parameters}
 *       accepts it in the body (probe 9), so this is an ordinary create on the module allowlist.
 *   <li>⚠️ <strong>A duplicate name is a 500 that stores nothing</strong>, case-insensitively
 *       (probe 41). {@code AlmKnownRefusals} turns it into a {@code REJECTED} carrying ALM's
 *       message, so verification never runs and cannot mistake the existing parameter for this one.
 *   <li>{@code description} and {@code default-value} are memo fields, so ALM parses them as HTML.
 *       They arrive here as <strong>plain text</strong> and are escaped, with line breaks turned
 *       into {@code <br>} — a parameter value of {@code a<b} is a value, not markup.
 * </ul>
 */
@Service
public class ParameterService {

    private final RecordService records;

    public ParameterService(RecordService records) {
        this.records = records;
    }

    /**
     * Adds one parameter to a test.
     *
     * @param testId       the test the parameter belongs to; must be a record id
     * @param name         required. Length and duplicates are ALM's call — both refusals are clean
     *                     and specific (a 400 naming the 255 limit, and the duplicate rule above)
     * @param description  plain text, optional
     * @param defaultValue plain text, optional
     */
    public WriteDto.WriteResponse create(AlmProjectRef project, String testId, String name,
                                         String description, String defaultValue) {
        if (testId == null || !testId.matches("\\d+")) {
            throw new IllegalArgumentException("a test id is required, got '" + testId + "'");
        }
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("a parameter name is required");
        }

        Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("parent-id", List.of(testId));
        fields.put("name", List.of(trimmed));
        fields.put("ref-count", List.of("0"));
        putText(fields, "description", description);
        putText(fields, "default-value", defaultValue);

        // A parameter's name is unique within its test (probe 41), so the pair identifies the row
        // a 5xx create may have committed — exactly one match or none.
        Map<String, String> identity = new LinkedHashMap<>();
        identity.put("parent-id", testId);
        identity.put("name", trimmed);
        return records.create(project, "test-parameters", fields, identity);
    }

    /**
     * Edits one parameter in place: any of its name, description and default value.
     *
     * <p>Plain text in, exactly like {@link #create}. That symmetry is the reason this is not the
     * generic {@code PUT test-parameters/{id}}: the two memo fields would otherwise need the SPA to
     * build HTML, and a value of {@code a<b} typed into one route would be stored differently from the
     * same value typed into the other.
     *
     * <p>What probe 41 established for these writes:
     * <ul>
     *   <li>A <strong>rename carries the design steps with it</strong> — {@code <<<old>>>} becomes
     *       {@code <<<new>>>} in the step text — so a parameter that steps use may be renamed.
     *   <li>⚠️ A rename onto a name the test already has (case-insensitively) is the same 500 as a
     *       duplicate create, and changes nothing. {@code AlmKnownRefusals} reports it as
     *       {@code REJECTED}.
     *   <li>{@code order} is deliberately not editable: ALM does not renumber the siblings.
     * </ul>
     *
     * @param name           null leaves it unchanged; blank is refused (ALM requires one)
     * @param description    null leaves it unchanged; blank clears it
     * @param defaultValue   null leaves it unchanged; blank clears it
     * @param expectedValues the row's values as the caller displayed them, for the stale-write check
     *                       — compared against ALM's stored form, so they are the raw values read,
     *                       not the plain text shown
     */
    public WriteDto.WriteResponse update(AlmProjectRef project, String testId, String parameterId,
                                         String name, String description, String defaultValue,
                                         Map<String, List<String>> expectedValues) {
        if (testId == null || !testId.matches("\\d+")) {
            throw new IllegalArgumentException("a test id is required, got '" + testId + "'");
        }
        if (parameterId == null || !parameterId.matches("\\d+")) {
            throw new IllegalArgumentException("a parameter id is required, got '" + parameterId + "'");
        }

        Map<String, List<String>> fields = new LinkedHashMap<>();
        if (name != null) {
            String trimmed = name.strip();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException("a parameter name cannot be blank");
            }
            fields.put("name", List.of(trimmed));
        }
        putEdit(fields, "description", description);
        putEdit(fields, "default-value", defaultValue);
        if (fields.isEmpty()) {
            throw new IllegalArgumentException("nothing to change");
        }

        // The route names the test, so the write must not reach a parameter of a different one: a
        // stale tab, or a hand-built URL, would otherwise edit a stranger's row and report success.
        List<String> owner = records.currentValue(project, "test-parameters", parameterId, "parent-id");
        if (!owner.contains(testId)) {
            throw new IllegalArgumentException(
                    "parameter " + parameterId + " does not belong to test " + testId);
        }
        return records.update(project, "test-parameters", parameterId, fields, expectedValues);
    }

    /** An edited memo: blank clears the field, anything else is plain text made HTML. */
    private static void putEdit(Map<String, List<String>> fields, String field, String text) {
        if (text != null) {
            fields.put(field, List.of(text.isBlank() ? "" : asHtml(text.strip())));
        }
    }

    private static void putText(Map<String, List<String>> fields, String field, String text) {
        if (text != null && !text.isBlank()) {
            fields.put(field, List.of(asHtml(text.strip())));
        }
    }

    /**
     * Plain text as the HTML a memo field holds: escaped, with line breaks kept as {@code <br>}.
     *
     * <p>The conversion is safe to do here, unlike in the general validator, because this route
     * <em>declares</em> its input to be plain text — there is no guessing which newlines mattered.
     */
    static String asHtml(String text) {
        String escaped = text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
        return escaped.replace("\r\n", "\n").replace("\r", "\n").replace("\n", "<br>");
    }
}
