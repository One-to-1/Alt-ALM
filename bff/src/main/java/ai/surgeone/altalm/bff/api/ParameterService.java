package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Adding a parameter to a test — the one write on the Parameters tab that is not an ordinary row.
 *
 * <p>Editing and deleting a parameter are plain {@code PUT}/{@code DELETE} on
 * {@code test-parameters/{id}} and go through {@link RecordService} like any other row. Creating one
 * needs a body the SPA should not have to know how to build, which is what this class is for.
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
