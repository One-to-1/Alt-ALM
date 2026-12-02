package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmList;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Risk-based testing's "Analyze" and "Analyze and Apply to Children" (#18) over one analysis requirement.
 *
 * <p>{@link #preview} reads and computes, writes nothing. {@link #apply} computes again from fresh reads —
 * never from a preview the caller hands back — and writes each analyzed requirement's
 * {@code rbt-testing-level}, {@code rbt-testing-hours}, {@code rbt-last-analysis-date} and
 * {@code rbt-analysis-parent-req-id} ("Based on analysis requirement"), one write each through
 * {@link RecordService}. Probe 48: REST stores all four, although metadata marks them read-only.
 *
 * <p>⚠️ Refuses, rather than approximates, in two cases:
 * <ul>
 *   <li>the requirement's type is not an analysis type ({@code risk-analysis-type} 2 — Folder, Group);</li>
 *   <li>it carries its own analysis settings ({@code rbt-analysis-setup-data}, set in ALM's Risk Analysis
 *       tab). The user guide calls those "the initial settings for testing the analysis requirement and the
 *       assessment requirements under it", and their storage format is UNVERIFIED — computing with the
 *       project defaults instead would write numbers ALM's own Analyze would not.</li>
 * </ul>
 * Not written: {@code rbt-analysis-result-data} (the analysis requirement's totals memo; format UNVERIFIED).
 */
@Service
public class RbtService {

    static final String BI = "rbt-effective-bsns-impact";
    static final String FP = "rbt-effective-fail-prob";
    static final String FC = "rbt-effective-func-cmplx";
    static final String RISK = "rbt-effective-risk";
    static final String LEVEL = "rbt-testing-level";
    static final String HOURS = "rbt-testing-hours";
    static final String DATE = "rbt-last-analysis-date";
    static final String BASED_ON = "rbt-analysis-parent-req-id";
    static final String SETUP = "rbt-analysis-setup-data";
    private static final int MAX_REQUIREMENTS = 20_000;

    private final AlmEntityClient reads;
    private final AlmMetadataCatalog metadata;
    private final RecordService records;
    private final RbtPolicyStore policies;

    public RbtService(AlmEntityClient reads, AlmMetadataCatalog metadata, RecordService records,
                      RbtPolicyStore policies) {
        this.reads = reads;
        this.metadata = metadata;
        this.records = records;
        this.policies = policies;
    }

    /** The answer the SPA renders: either the analysis, or why there is none. */
    public record Preview(String requirementId, boolean available, String unavailableReason, String policySource,
                          String timeUnits, RbtAnalysis.Result result, RbtAnalysis.PolicyGrid policyGrid) {
    }

    public record Applied(String id, String outcome, String detail) {
    }

    public record ApplyResult(Preview analysis, List<Applied> writes) {
    }

    /**
     * Each requirement type's part in risk analysis — {@code analysis}, {@code assessment} or {@code none} —
     * keyed by type id. Metadata only, so the Risk panel knows what to show before anything is read.
     */
    public Map<String, String> kinds(AlmProjectRef project) {
        Map<String, String> out = new LinkedHashMap<>();
        for (AlmEntityType t : metadata.types(project, "requirement")) {
            out.put(t.id(), switch (t.riskAnalysisType()) {
                case AlmEntityType.RISK_ANALYSIS -> "analysis";
                case AlmEntityType.RISK_ASSESSMENT -> "assessment";
                default -> "none";
            });
        }
        return out;
    }

    public Preview preview(AlmProjectRef project, String requirementId) {
        return analyse(project, requirementId).preview();
    }

    public ApplyResult apply(AlmProjectRef project, String requirementId) {
        Analysed a = analyse(project, requirementId);
        if (!a.preview().available()) {
            return new ApplyResult(a.preview(), List.of());
        }
        String today = LocalDate.now().toString();
        List<Applied> writes = new ArrayList<>();
        for (RbtAnalysis.Row row : a.preview().result().rows()) {
            if (row.status() != RbtAnalysis.Status.ANALYZED) {
                continue;
            }
            Map<String, List<String>> fields = new LinkedHashMap<>();
            fields.put(LEVEL, List.of(row.testingLevel()));
            fields.put(HOURS, List.of(String.valueOf(row.testingHours())));
            fields.put(DATE, List.of(today));
            fields.put(BASED_ON, List.of(requirementId));
            writes.add(write(project, row.id(), fields));
        }
        writes.add(write(project, requirementId, Map.of(DATE, List.of(today))));
        return new ApplyResult(a.preview(), List.copyOf(writes));
    }

    private Applied write(AlmProjectRef project, String id, Map<String, List<String>> fields) {
        try {
            WriteDto.WriteResponse r = records.update(project, "requirements", id, fields, Map.of());
            return new Applied(id, r.outcome(), r.detail());
        } catch (RuntimeException e) {
            return new Applied(id, "REJECTED", e.getMessage());
        }
    }

    private record Analysed(Preview preview) {
    }

    private Analysed analyse(AlmProjectRef project, String requirementId) {
        if (requirementId == null || !requirementId.matches("\\d+")) {
            throw new IllegalArgumentException("a requirement id is required");
        }
        Map<String, AlmEntityType> types = metadata.types(project, "requirement").stream()
                .collect(Collectors.toMap(AlmEntityType::id, Function.identity(), (x, y) -> x));
        List<AlmEntityPage.AlmEntity> all = reads.pageAll(project, "requirements", AlmQuery.none().fields(
                "id", "name", "parent-id", "type-id", BI, FP, FC, RISK, SETUP, "rbt-ignore-in-analysis",
                "rbt-use-custom-tl-and-te", "rbt-custom-testing-level", "rbt-custom-testing-hours",
                "rbt-rnd-estim-effort-hours"), MAX_REQUIREMENTS);
        AlmEntityPage.AlmEntity root = all.stream()
                .filter(e -> requirementId.equals(e.id().orElse(null))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no requirement " + requirementId + " in this project"));

        AlmEntityType rootType = types.get(root.first("type-id").orElse(""));
        if (rootType == null || !AlmEntityType.RISK_ANALYSIS.equals(rootType.riskAnalysisType())) {
            return unavailable(requirementId, "Only an analysis requirement can be analyzed — in this project that "
                    + "is a requirement of type " + typesOfKind(types, AlmEntityType.RISK_ANALYSIS) + ".");
        }
        if (hasText(root.first(SETUP).orElse(""))) {
            return unavailable(requirementId, "This requirement has its own analysis settings, set in ALM's Risk "
                    + "Analysis tab. Alt-ALM cannot read them yet, so analyzing it with the project's defaults "
                    + "would not match ALM — analyze it in ALM.");
        }
        RbtPolicyStore.Lookup lookup = policies.forProject(project);
        if (lookup instanceof RbtPolicyStore.Missing missing) {
            return unavailable(requirementId, missing.reason());
        }
        RbtPolicy policy = ((RbtPolicyStore.Found) lookup).policy();

        // Every assessment requirement anywhere below it — the guide's "assessment requirements under the
        // analysis requirement". A nested analysis requirement is walked through, not stopped at.
        Map<String, List<AlmEntityPage.AlmEntity>> children = new HashMap<>();
        for (AlmEntityPage.AlmEntity e : all) {
            children.computeIfAbsent(e.first("parent-id").orElse(""), k -> new ArrayList<>()).add(e);
        }
        List<RbtAnalysis.Input> inputs = new ArrayList<>();
        ArrayDeque<String> todo = new ArrayDeque<>(List.of(requirementId));
        while (!todo.isEmpty()) {
            for (AlmEntityPage.AlmEntity e : children.getOrDefault(todo.pop(), List.of())) {
                String id = e.id().orElse("");
                todo.push(id);
                AlmEntityType t = types.get(e.first("type-id").orElse(""));
                if (t != null && AlmEntityType.RISK_ASSESSMENT.equals(t.riskAnalysisType())) {
                    inputs.add(new RbtAnalysis.Input(id, e.first("name").orElse(""), e.first(BI).orElse(""),
                            e.first(FP).orElse(""), e.first(FC).orElse(""), e.first(RISK).orElse(""),
                            "Y".equals(e.first("rbt-ignore-in-analysis").orElse("")),
                            "Y".equals(e.first("rbt-use-custom-tl-and-te").orElse("")),
                            e.first("rbt-custom-testing-level").orElse(""),
                            e.first("rbt-custom-testing-hours").orElse(""),
                            e.first("rbt-rnd-estim-effort-hours").orElse("")));
                }
            }
        }
        inputs.sort(java.util.Comparator.comparingLong(i -> Long.parseLong(i.id())));

        RbtAnalysis.Levels levels = new RbtAnalysis.Levels(items(project, BI), items(project, FP), items(project, FC),
                items(project, RISK), items(project, LEVEL));
        return new Analysed(new Preview(requirementId, true, null, policy.source(), policy.displayedTimeUnits(),
                RbtAnalysis.analyze(inputs, policy, levels), RbtAnalysis.policyGrid(policy, levels)));
    }

    /** The field's lookup list, in ALM's order — position is the level. */
    private List<String> items(AlmProjectRef project, String field) {
        int listId = metadata.fields(project, "requirement").stream()
                .filter(f -> f.name().equals(field)).map(FieldDescriptor::listId).findFirst().orElse(0);
        return metadata.list(project, listId).map(AlmList::items).orElse(List.of()).stream()
                .map(AlmList.AlmListItem::value).toList();
    }

    private static Analysed unavailable(String id, String reason) {
        return new Analysed(new Preview(id, false, reason, null, null, null, null));
    }

    private static String typesOfKind(Map<String, AlmEntityType> types, String kind) {
        String names = types.values().stream().filter(t -> kind.equals(t.riskAnalysisType()))
                .map(AlmEntityType::name).sorted().collect(Collectors.joining(" or "));
        return names.isEmpty() ? "(none)" : names;
    }

    /** A memo is "empty" when it holds no text once its HTML document wrapper is stripped. */
    static boolean hasText(String memo) {
        return !memo.replaceAll("<[^>]*>", " ").replace("&nbsp;", " ").isBlank();
    }
}
