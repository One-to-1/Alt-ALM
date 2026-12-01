package ai.surgeone.altalm.bff.api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * One project's risk-based testing policy (#18) — the four lookup tables ALM's "Analyze" uses.
 *
 * <p>Only OTA can read them ({@code Customization.RBT}, probe 12), so they arrive as a file written by
 * {@code scripts/probe/rbt-policy-export.ps1} rather than over REST. <strong>Per-project admin config,
 * never hardcoded</strong>: the sandbox's testing policy happens to ignore functional complexity, which
 * says nothing about any other project.
 *
 * <p>Every index is 1-based and <em>positional</em> — level {@code n} is the n-th item of the field's
 * lookup list (A/B/C, 1/2/3, 1-Full…4-None). ⚠️ The axis order is from the OTA type library's own
 * parameter names (2026-12-01): {@code RiskCalculationMatrix(BILevel, FPLevel)} and
 * {@code TestingPolicyMatrix(RiskLevel, FCLevel)}. No document states it, and the sandbox's risk matrix is
 * symmetric, so behaviour could not have told.
 *
 * @param riskCalculationMatrix   [business criticality][failure probability] → risk level (1..3)
 * @param testingPolicyMatrix     [risk][functional complexity] → testing level (1..4)
 * @param testingLevelPercentage  per testing level, the share of full testing time (Full = 100, None = 0)
 * @param testingEffortForFcLevel per functional complexity, the time to test fully ("Hours needed to test
 *                                a requirement with the given Functional Complexity", OTA typelib)
 * @param displayedTimeUnits      ALM's display unit for results; the stored numbers are hours
 * @param source                  where the values came from, shown to the user
 */
public record RbtPolicy(int[][] riskCalculationMatrix, int[][] testingPolicyMatrix, int[] testingLevelPercentage,
                        double[] testingEffortForFcLevel, String displayedTimeUnits, String source) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public RbtPolicy {
        check(riskCalculationMatrix, 3, 3, 1, 3, "riskCalculationMatrix");
        check(testingPolicyMatrix, 3, 3, 1, 4, "testingPolicyMatrix");
        if (testingLevelPercentage == null || testingLevelPercentage.length != 4) {
            throw new IllegalArgumentException("testingLevelPercentage must have 4 entries (Full, Partial, Basic, None)");
        }
        for (int p : testingLevelPercentage) {
            if (p < 0 || p > 100) {
                throw new IllegalArgumentException("testingLevelPercentage entries must be 0..100");
            }
        }
        if (testingEffortForFcLevel == null || testingEffortForFcLevel.length != 3) {
            throw new IllegalArgumentException("testingEffortForFcLevel must have 3 entries (one per complexity)");
        }
        for (double h : testingEffortForFcLevel) {
            if (h < 0 || Double.isNaN(h)) {
                throw new IllegalArgumentException("testingEffortForFcLevel entries must be >= 0");
            }
        }
        displayedTimeUnits = displayedTimeUnits == null ? "" : displayedTimeUnits;
        source = source == null ? "" : source;
    }

    /** Risk level 1..3 for business criticality and failure probability levels 1..3. */
    public int risk(int bi, int fp) {
        return riskCalculationMatrix[bi - 1][fp - 1];
    }

    /** Testing level 1..4 for risk and functional complexity levels 1..3. */
    public int testingLevel(int risk, int fc) {
        return testingPolicyMatrix[risk - 1][fc - 1];
    }

    /**
     * Testing time for a level and complexity: full time for the complexity × the level's share.
     * The 26.1 user guide's worked example: 20 h full, Partial 75 % → 15 h. Estimated development time is
     * not an input ("does not affect the risk analysis").
     */
    public double testingTime(int level, int fc) {
        return testingEffortForFcLevel[fc - 1] * testingLevelPercentage[level - 1] / 100.0;
    }

    /** Reads the export format ({@code alt-alm.rbt-policy/1}); refuses anything else rather than guess. */
    public static RbtPolicy parse(String json) {
        JsonNode root = MAPPER.readTree(json);
        if (!"alt-alm.rbt-policy/1".equals(root.path("format").asString(""))) {
            throw new IllegalArgumentException("not an alt-alm.rbt-policy/1 file");
        }
        String source = root.path("source").asString("") + " (captured " + root.path("capturedAt").asString("?") + ")";
        return new RbtPolicy(grid(root.path("riskCalculationMatrix")), grid(root.path("testingPolicyMatrix")),
                ints(root.path("testingLevelPercentage")), doubles(root.path("testingEffortForFcLevel")),
                root.path("displayedTimeUnits").asString(""), source);
    }

    private static int[][] grid(JsonNode n) {
        if (!n.isArray()) {
            return null;
        }
        int[][] out = new int[n.size()][];
        for (int i = 0; i < n.size(); i++) {
            out[i] = ints(n.get(i));
        }
        return out;
    }

    private static int[] ints(JsonNode n) {
        if (n == null || !n.isArray()) {
            return null;
        }
        int[] out = new int[n.size()];
        for (int i = 0; i < n.size(); i++) {
            out[i] = n.get(i).asInt();
        }
        return out;
    }

    private static double[] doubles(JsonNode n) {
        if (n == null || !n.isArray()) {
            return null;
        }
        double[] out = new double[n.size()];
        for (int i = 0; i < n.size(); i++) {
            out[i] = n.get(i).asDouble();
        }
        return out;
    }

    private static void check(int[][] grid, int rows, int cols, int min, int max, String what) {
        if (grid == null || grid.length != rows) {
            throw new IllegalArgumentException(what + " must be " + rows + "x" + cols);
        }
        for (int[] row : grid) {
            if (row == null || row.length != cols) {
                throw new IllegalArgumentException(what + " must be " + rows + "x" + cols);
            }
            for (int v : row) {
                if (v < min || v > max) {
                    throw new IllegalArgumentException(what + " values must be " + min + ".." + max);
                }
            }
        }
    }
}
