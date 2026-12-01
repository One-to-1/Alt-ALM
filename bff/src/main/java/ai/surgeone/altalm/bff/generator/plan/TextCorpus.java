package ai.surgeone.altalm.bff.generator.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic filler prose for memo fields — a fixed, in-code vocabulary, never anything read
 * from a project.
 *
 * <p>The vocabulary is generic test-management wording, so a generated design step reads like one
 * ("Open the order screen and submit the form") without any record of a real project ever being the
 * source: other projects' data never enters the repo (CLAUDE.md), and a corpus seeded from it would
 * be exactly that. Every draw is from the caller's {@link SplitMix64}, so the same seed writes the
 * same text.
 */
public final class TextCorpus {

    private static final List<String> VERBS = List.of(
            "Open", "Select", "Enter", "Submit", "Verify", "Confirm", "Navigate to", "Close",
            "Refresh", "Search for", "Export", "Save");
    private static final List<String> OBJECTS = List.of(
            "the order screen", "the customer record", "the login form", "the report filter",
            "the invoice list", "the settings page", "the search results", "the approval queue",
            "the account summary", "the shipping details", "the audit view", "the dashboard");
    private static final List<String> OUTCOMES = List.of(
            "the page loads without errors", "the record is saved", "a confirmation is shown",
            "the totals match the input", "the list is sorted by date", "no warning is displayed",
            "the status changes to Ready", "the field keeps its value", "the change appears in history",
            "the export file is created");
    private static final List<String> SYMPTOMS = List.of(
            "fails to save", "shows the wrong total", "times out", "loses the selected filter",
            "displays a blank page", "rejects a valid date", "duplicates the last row",
            "ignores the sort order");

    private TextCorpus() {
    }

    /** An instruction, e.g. "Open the order screen." */
    public static String action(SplitMix64 r) {
        return r.pick(VERBS) + " " + r.pick(OBJECTS) + ".";
    }

    /** An expected result, e.g. "The record is saved." */
    public static String expectation(SplitMix64 r) {
        return capitalise(r.pick(OUTCOMES)) + ".";
    }

    /** A defect summary sentence, e.g. "The invoice list times out." */
    public static String symptom(SplitMix64 r) {
        return capitalise(r.pick(OBJECTS)) + " " + r.pick(SYMPTOMS) + ".";
    }

    /** Between {@code min} and {@code max} sentences of the given kind. */
    public static List<String> sentences(SplitMix64 r, int min, int max, java.util.function.Function<SplitMix64, String> kind) {
        int n = min + r.nextInt(max - min + 1);
        List<String> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(kind.apply(r));
        }
        return out;
    }

    private static String capitalise(String s) {
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }
}
