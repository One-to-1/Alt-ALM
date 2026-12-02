package ai.surgeone.altalm.bff.api;

import java.util.ArrayList;
import java.util.List;

/**
 * ALM's "Analyze" (#18) as a pure function: assessment requirements + a project's {@link RbtPolicy} →
 * a testing level and time per requirement, and the totals.
 *
 * <p>What it follows, and from where:
 * <ul>
 *   <li><strong>Who is counted</strong> — the 26.1 user guide: a requirement without Business Criticality,
 *       Failure Probability and Functional Complexity "is not included in the risk analysis", and
 *       "Exclude from analysis" ignores it. Both are reported, not dropped.</li>
 *   <li><strong>Risk</strong> — ALM's own {@code rbt-effective-risk} when present: ALM recomputes it on the
 *       server whenever an input changes, honouring a custom risk (probe 48). Only when it is blank is it
 *       computed here from the policy's risk matrix.</li>
 *   <li><strong>Testing level / time</strong> — the policy's grid for (risk, complexity), and full time for
 *       the complexity × the level's percentage. ALM does NOT compute these on write (probe 48), which is
 *       why Analyze exists.</li>
 *   <li><strong>Whole hours</strong> — ALM stores {@code rbt-testing-hours} (and the custom and RnD hours) as
 *       an <em>Integer</em>: a decimal is a clean 400 {@code qccore.invalid-value-type-for-field} (2026-12-01,
 *       live). So the time written is rounded to the nearest hour, and the exact figure is kept beside it.
 *       ⚠️ How ALM's own Analyze rounds is UNVERIFIED (nearest, up or down); nearest is Alt-ALM's choice.</li>
 *   <li><strong>Custom results</strong> — "Use these for the next calculation": with
 *       {@code rbt-use-custom-tl-and-te = Y} the custom level and time are used instead.</li>
 * </ul>
 * Levels are positional in the fields' lookup lists, which the caller supplies.
 */
public final class RbtAnalysis {

    private RbtAnalysis() {
    }

    /** One assessment requirement's inputs, as ALM stores them (labels, not indices). */
    public record Input(String id, String name, String businessCriticality, String failureProbability,
                        String functionalComplexity, String effectiveRisk, boolean excluded,
                        boolean useCustomResults, String customTestingLevel, String customTestingHours,
                        String estimatedDevelopmentHours) {
    }

    /** The lookup lists, in ALM's order: item n is level n. */
    public record Levels(List<String> businessCriticality, List<String> failureProbability,
                         List<String> functionalComplexity, List<String> risk, List<String> testingLevel) {
    }

    public enum Status { ANALYZED, EXCLUDED, NOT_ASSESSED }

    /**
     * @param testingLevel the label to write to {@code rbt-testing-level}; null unless ANALYZED
     * @param testingHours the whole hours to write to {@code rbt-testing-hours}; null unless ANALYZED
     * @param exactHours   the unrounded time, for display; null unless ANALYZED
     * @param custom       whether the requirement's own custom results were used
     * @param note         why it was not analyzed, for the user
     */
    public record Row(String id, String name, Status status, String risk, String functionalComplexity,
                      String testingLevel, Long testingHours, Double exactHours, boolean custom, String note) {
    }

    public record Result(List<Row> rows, int analyzed, int excluded, int notAssessed,
                         double requiredTestingHours, double requiredDevelopmentHours) {
    }

    /**
     * The testing policy as labels — for each risk level (rows, in the risk list's order) and functional
     * complexity level (columns), the testing level the policy assigns. What the Risk panel draws as its
     * heat grid, so the user sees the whole policy and not only the cells their requirements fall in.
     * A cell whose level the project's list does not have is null, never a guessed label. {@code levels} is
     * the testing-level list in ALM's order (first = most testing), which is what the shading follows.
     */
    public record PolicyGrid(List<String> risk, List<String> complexity, List<List<String>> testingLevel,
                             List<String> levels) {
    }

    public static PolicyGrid policyGrid(RbtPolicy policy, Levels levels) {
        List<String> risk = levels.risk() == null ? List.of() : levels.risk().stream().limit(3).toList();
        List<String> fc = levels.functionalComplexity() == null ? List.of()
                : levels.functionalComplexity().stream().limit(3).toList();
        List<List<String>> grid = new ArrayList<>();
        for (int r = 1; r <= risk.size(); r++) {
            List<String> row = new ArrayList<>();
            for (int c = 1; c <= fc.size(); c++) {
                row.add(label(levels.testingLevel(), policy.testingLevel(r, c)));
            }
            grid.add(java.util.Collections.unmodifiableList(row));
        }
        List<String> all = levels.testingLevel() == null ? List.of() : List.copyOf(levels.testingLevel());
        return new PolicyGrid(risk, fc, List.copyOf(grid), all);
    }

    public static Result analyze(List<Input> inputs, RbtPolicy policy, Levels levels) {
        List<Row> rows = new ArrayList<>(inputs.size());
        double testing = 0;
        double development = 0;
        int analyzed = 0;
        int excluded = 0;
        int notAssessed = 0;
        for (Input in : inputs) {
            if (in.excluded()) {
                rows.add(new Row(in.id(), in.name(), Status.EXCLUDED, null, null, null, null, null, false,
                        "Excluded from analysis"));
                excluded++;
                continue;
            }
            int bi = level(levels.businessCriticality(), in.businessCriticality());
            int fp = level(levels.failureProbability(), in.failureProbability());
            int fc = level(levels.functionalComplexity(), in.functionalComplexity());
            List<String> missing = new ArrayList<>();
            if (bi == 0) missing.add("Business Criticality");
            if (fp == 0) missing.add("Failure Probability");
            if (fc == 0) missing.add("Functional Complexity");
            if (!missing.isEmpty()) {
                rows.add(new Row(in.id(), in.name(), Status.NOT_ASSESSED, null, null, null, null, null, false,
                        "No " + String.join(", ", missing)));
                notAssessed++;
                continue;
            }
            int risk = level(levels.risk(), in.effectiveRisk());
            if (risk == 0) {
                risk = policy.risk(bi, fp);
            }
            String riskLabel = label(levels.risk(), risk);
            String fcLabel = label(levels.functionalComplexity(), fc);

            String levelLabel;
            double hours;
            boolean custom = false;
            if (in.useCustomResults() && level(levels.testingLevel(), in.customTestingLevel()) > 0) {
                custom = true;
                levelLabel = in.customTestingLevel();
                Double h = number(in.customTestingHours());
                hours = h != null ? h
                        : policy.testingTime(level(levels.testingLevel(), in.customTestingLevel()), fc);
            } else {
                int tl = policy.testingLevel(risk, fc);
                levelLabel = label(levels.testingLevel(), tl);
                hours = policy.testingTime(tl, fc);
            }
            if (levelLabel == null || riskLabel == null) {
                rows.add(new Row(in.id(), in.name(), Status.NOT_ASSESSED, riskLabel, fcLabel, null, null, null, false,
                        "The policy names a level this project's lookup list does not have"));
                notAssessed++;
                continue;
            }
            long whole = Math.round(hours);
            rows.add(new Row(in.id(), in.name(), Status.ANALYZED, riskLabel, fcLabel, levelLabel, whole,
                    Math.round(hours * 100) / 100.0, custom, null));
            analyzed++;
            testing += whole;
            Double dev = number(in.estimatedDevelopmentHours());
            if (dev != null) {
                development += dev;
            }
        }
        return new Result(List.copyOf(rows), analyzed, excluded, notAssessed,
                Math.round(testing * 100) / 100.0, Math.round(development * 100) / 100.0);
    }

    /** 1-based position of {@code value} in {@code items}, or 0 when blank or unknown. */
    static int level(List<String> items, String value) {
        if (value == null || value.isBlank() || items == null) {
            return 0;
        }
        int i = items.indexOf(value);
        return i < 0 ? 0 : i + 1;
    }

    private static String label(List<String> items, int level) {
        return items != null && level >= 1 && level <= items.size() ? items.get(level - 1) : null;
    }

    private static Double number(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
