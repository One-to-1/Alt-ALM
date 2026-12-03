package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * Draws an ALM Summary graph from its own definition (probe 61): the X axis and optional group-by are counted with
 * the same server-side group-by the grid uses (#157, probe 47), so the numbers are ALM's, not ours. READ-ONLY.
 *
 * <p><strong>Refuses rather than approximates.</strong> A definition carrying a filter (ALM's "Frec" format, which
 * Alt-ALM does not interpret), summing a field instead of counting, of another graph kind, about an entity this BFF
 * does not read, or naming a column this project does not have, gets {@link Unsupported} with the reason. Drawing
 * such a graph unfiltered, or with counts, would show numbers that disagree with ALM's - and look right.
 */
@Service
public class AnalysisGraphService {

    public record Axis(String name, String label) {
    }

    /** One condition the graph's own filter applies, by field label - shown with the chart, never hidden. */
    public record AppliedFilter(String field, String label, String condition) {
    }

    /** {@code buckets} is the grid's group shape: {@code value, label, size, children}. */
    public record Graph(String collection, Axis x, Axis groupBy, List<AppliedFilter> filters,
                        List<Map<String, Object>> buckets) {
    }

    public static final class Unsupported extends RuntimeException {
        Unsupported(String reason) {
            super(reason);
        }
    }

    private final AnalysisService analysis;
    private final AlmMetadataCatalog metadata;
    private final GridService grids;

    public AnalysisGraphService(AnalysisService analysis, AlmMetadataCatalog metadata, GridService grids) {
        this.analysis = analysis;
        this.metadata = metadata;
        this.grids = grids;
    }

    /** @throws NoSuchElementException when the item does not exist */
    public Graph draw(AlmProjectRef project, String id) {
        AnalysisService.Detail detail = analysis.detail(project, id).orElseThrow();
        AnalysisService.Item item = detail.item();
        if (!"SummaryGraph".equals(item.subType())) {
            throw new Unsupported("Only summary graphs are drawn so far; this one is " + kindOf(item.subType()) + ".");
        }
        AnalysisService.GraphDefinition def = detail.graph();
        if (def == null || def.xAxisField() == null) {
            throw new Unsupported("This graph's definition could not be read.");
        }
        if (def.sumOfField() != null) {
            throw new Unsupported("This graph adds up a field rather than counting records; Alt-ALM draws counts only.");
        }
        String entity = item.module();
        String collection = entity == null ? null : AlmCollections.moduleOf(entity).orElse(null);
        if (collection == null) {
            throw new Unsupported("Graphs about " + (entity == null ? "this entity" : entity + "s")
                    + " cannot be drawn here: Alt-ALM does not read that module.");
        }
        List<FieldDescriptor> fields = metadata.fields(project, entity);
        Axis x = axis(fields, def.xAxisField());
        Axis groupBy = def.groupByField() == null ? null : axis(fields, def.groupByField());
        String levels = groupBy == null || groupBy.name().equals(x.name()) ? x.name() : x.name() + "," + groupBy.name();
        List<AppliedFilter> applied = new java.util.ArrayList<>();
        AlmQuery query = filterOf(fields, def.filter(), applied);
        try {
            return new Graph(collection, x, groupBy, List.copyOf(applied),
                    grids.groups(project, collection, levels, query));
        } catch (IllegalArgumentException e) {
            if (query != null && e.getMessage() != null && e.getMessage().startsWith("ALM rejected the read")) {
                // A 4xx on the translated filter (AlmEntityClient turns those into IllegalArgumentException).
                throw new Unsupported("ALM would not apply this graph's filter over REST, so it is not drawn.");
            }
            // GridService refuses a field this project's metadata marks not groupable (probe 50) - a real limit.
            throw new Unsupported(e.getMessage());
        } catch (AlmReadRetry.ReadFailedException e) {
            if (query == null) {
                throw e;
            }
            // The filter is ALM's own text, translated; if ALM will not take it over REST, say so - never retry it
            // unfiltered.
            throw new Unsupported("ALM would not apply this graph's filter over REST, so it is not drawn.");
        }
    }

    /** Characters that would let a filter value close its own clause and start another. */
    private static final String STRUCTURE = "[]{};";

    /**
     * The graph's own filter as a REST query, or null when it filters nothing. Every condition must be on one of
     * this record type's own fields and stay inside its brackets; anything else is refused, not dropped.
     */
    private static AlmQuery filterOf(List<FieldDescriptor> fields, String frec, List<AppliedFilter> applied) {
        List<FrecFilter.Condition> conditions;
        try {
            conditions = FrecFilter.conditions(frec);
        } catch (IllegalArgumentException e) {
            throw new Unsupported("This graph has a filter in a form Alt-ALM does not read. Drawing it without the "
                    + "filter would show different numbers from ALM's.");
        }
        if (conditions.isEmpty()) {
            return null;
        }
        AlmQuery query = AlmQuery.none();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (FrecFilter.Condition c : conditions) {
            Axis field = fields.stream()
                    .filter(f -> f.physicalName() != null && f.physicalName().equalsIgnoreCase(c.column()))
                    .findFirst()
                    .map(f -> new Axis(f.name(), f.label() == null || f.label().isBlank() ? f.name() : f.label()))
                    .orElseThrow(() -> new Unsupported("This graph filters on a column (" + c.column()
                            + ") that is not one of this record type's own fields, which Alt-ALM does not do yet."));
            if (c.logicalFilter().chars().anyMatch(ch -> STRUCTURE.indexOf(ch) >= 0)) {
                throw new Unsupported("This graph's filter on " + field.label() + " uses characters Alt-ALM will not "
                        + "pass to ALM's query.");
            }
            if (!seen.add(field.name())) {
                throw new Unsupported("This graph filters " + field.label() + " twice, which Alt-ALM does not combine.");
            }
            query = query.filterRaw(field.name(), java.net.URLEncoder.encode(c.logicalFilter(),
                    java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20"));
            applied.add(new AppliedFilter(field.name(), field.label(), c.logicalFilter()));
        }
        return query;
    }

    /** ALM stores the axis by PHYSICAL column name; the group-by API takes the logical one. */
    private static Axis axis(List<FieldDescriptor> fields, String physical) {
        return fields.stream()
                .filter(f -> f.physicalName() != null && f.physicalName().equalsIgnoreCase(physical))
                .findFirst()
                .map(f -> new Axis(f.name(), f.label() == null || f.label().isBlank() ? f.name() : f.label()))
                .orElseThrow(() -> new Unsupported("This graph counts by a column (" + physical
                        + ") that is not one of this record type's own fields - ALM graphs can count by a related "
                        + "record's field, which Alt-ALM does not do yet."));
    }

    /** "a progress graph", "an age graph" - for a sentence, not a heading. */
    static String kindOf(String subType) {
        if (subType == null) {
            return "a different kind of item";
        }
        String words = subType.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(java.util.Locale.ROOT);
        return ("aeiou".indexOf(words.charAt(0)) >= 0 ? "an " : "a ") + words;
    }
}
