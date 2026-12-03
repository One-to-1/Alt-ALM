package ai.surgeone.altalm.bff.api;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ALM's "Frec" filter text, as an analysis item's definition stores it (probe 62):
 *
 * <pre>[Filter]{  TableName:TESTCYCL,  ColumnName:TC_STATUS,  LogicalFilter:Blocked,  VisualFilter:Blocked,  NO_CASE:  }</pre>
 *
 * <p>One {@code {...}} block per column. A block with no {@code LogicalFilter} carries only a sort order and filters
 * nothing - the sandbox's run graph had two of those and no condition at all. Column names can carry an ordering
 * prefix ({@code \00000011\RN_EXECUTION_DATE}), which is stripped.
 *
 * <p>Only what is recognised is accepted; anything else is refused ({@link IllegalArgumentException}) so a caller
 * can say "this filter is not read" instead of drawing an unfiltered graph that looks right.
 */
final class FrecFilter {

    /** One condition: the value is ALM's own filter grammar ({@code Blocked}, {@code "Not Completed"}, {@code >=5}). */
    record Condition(String table, String column, String logicalFilter) {
    }

    private static final Pattern BLOCK = Pattern.compile("\\{([^{}]*)}");
    private static final Pattern KEY = Pattern.compile("(?:^|,)\\s*([A-Za-z_]+):");
    private static final Pattern ORDER_PREFIX = Pattern.compile("^\\\\\\d+\\\\");

    private FrecFilter() {
    }

    /** The filtering conditions in {@code frec}; empty for a blank or sort-only filter. */
    static List<Condition> conditions(String frec) {
        if (frec == null || frec.isBlank()) {
            return List.of();
        }
        String text = frec.strip();
        if (!text.startsWith("[Filter]")) {
            throw new IllegalArgumentException("not a Frec filter");
        }
        String body = text.substring("[Filter]".length());
        List<Condition> out = new ArrayList<>();
        Matcher blocks = BLOCK.matcher(body);
        int consumed = 0;
        while (blocks.find()) {
            if (!body.substring(consumed, blocks.start()).isBlank()) {
                throw new IllegalArgumentException("unexpected text between filter blocks");
            }
            consumed = blocks.end();
            java.util.Map<String, String> kv = pairs(blocks.group(1));
            String logical = kv.getOrDefault("LogicalFilter", "").strip();
            if (logical.isEmpty()) {
                continue;
            }
            String column = ORDER_PREFIX.matcher(kv.getOrDefault("ColumnName", "").strip()).replaceFirst("");
            if (column.isEmpty()) {
                throw new IllegalArgumentException("a filter block names no column");
            }
            out.add(new Condition(kv.getOrDefault("TableName", "").strip(), column, logical));
        }
        if (!body.substring(consumed).isBlank()) {
            throw new IllegalArgumentException("unexpected text after the filter blocks");
        }
        return out;
    }

    private static java.util.Map<String, String> pairs(String block) {
        java.util.Map<String, String> kv = new java.util.LinkedHashMap<>();
        Matcher keys = KEY.matcher(block);
        List<int[]> spans = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (keys.find()) {
            names.add(keys.group(1));
            spans.add(new int[] {keys.start(), keys.end()});
        }
        for (int i = 0; i < names.size(); i++) {
            int from = spans.get(i)[1];
            int to = i + 1 < names.size() ? spans.get(i + 1)[0] : block.length();
            String value = block.substring(from, to).strip();
            if (value.endsWith(",")) {
                value = value.substring(0, value.length() - 1).strip();
            }
            if (kv.put(names.get(i), value) != null) {
                throw new IllegalArgumentException("a filter block repeats " + names.get(i));
            }
        }
        return kv;
    }
}
