package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Adding a test to a test set (P3, #68-#70): one {@code test-instance}, created with the three fields probe 5
 * verified — {@code cycle-id} (⚠️ the TEST SET's id, ALM's legacy name), {@code test-id} and {@code subtype-id}.
 *
 * <p>⚠️ The instance's subtype is <em>derived</em> from the test's, and not by a fixed prefix: the sandbox lists
 * {@code MANUAL} → {@code hp.qc.test-instance.MANUAL} but {@code EXTERNAL-TEST} →
 * {@code hp.qc.test-instance.external-test} and {@code LEANFT-TEST} → {@code custom.test-instance.LEANFT-TEST}
 * (2026-12-02). So the type is matched on its last segment, case-insensitively, against the project's own
 * test-instance types — and a test whose type has no match is refused, never given a guessed subtype.
 */
@Service
public class InstanceService {

    /** ALM's legacy name: on a test-instance, {@code cycle-id} is the test set (data-model §2.7). */
    static final String TEST_SET_FIELD = "cycle-id";

    private final RecordService records;
    private final AlmEntityClient reads;
    private final AlmMetadataCatalog metadata;

    public InstanceService(RecordService records, AlmEntityClient reads, AlmMetadataCatalog metadata) {
        this.records = records;
        this.reads = reads;
        this.metadata = metadata;
    }

    public WriteDto.WriteResponse add(AlmProjectRef project, String testSetId, String testId) {
        return add(project, testSetId, testId, null);
    }

    /**
     * @param knownTestType the test's {@code subtype-id} when the caller already knows it for certain — the
     *                      generator does, because it created the test with that type — saving one read per
     *                      instance; null reads it from ALM
     */
    public WriteDto.WriteResponse add(AlmProjectRef project, String testSetId, String testId, String knownTestType) {
        requireId(testSetId, "test set");
        requireId(testId, "test");
        String testType = knownTestType != null ? knownTestType
                : reads.page(project, "tests", AlmQuery.none().filter("id", testId).fields("id", "subtype-id"))
                        .entities().stream().findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("no test " + testId + " in this project"))
                        .first("subtype-id").orElse("");
        String instanceType = instanceTypeFor(metadata.types(project, "test-instance"), testType);

        Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put(TEST_SET_FIELD, List.of(testSetId));
        fields.put("test-id", List.of(testId));
        fields.put("subtype-id", List.of(instanceType));
        Map<String, String> identity = new LinkedHashMap<>();
        identity.put(TEST_SET_FIELD, testSetId);
        identity.put("test-id", testId);
        return records.create(project, "test-instances", fields, identity);
    }

    /** The project's test-instance type for a test type, by last segment, ignoring case — or a refusal. */
    static String instanceTypeFor(List<AlmEntityType> instanceTypes, String testType) {
        if (testType == null || testType.isBlank()) {
            throw new IllegalArgumentException("the test has no type, so its instance type cannot be chosen");
        }
        String want = testType.toLowerCase(Locale.ROOT);
        List<String> matches = instanceTypes.stream().map(AlmEntityType::id)
                .filter(id -> id.substring(id.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT).equals(want))
                .toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException(matches.isEmpty()
                    ? "this project defines no test-instance type for tests of type " + testType
                    : "this project defines more than one test-instance type for tests of type " + testType);
        }
        return matches.getFirst();
    }

    private static void requireId(String id, String what) {
        if (id == null || !id.matches("\\d+")) {
            throw new IllegalArgumentException("a " + what + " id is required, got '" + id + "'");
        }
    }
}
