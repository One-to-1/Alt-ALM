package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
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

    /** {@code buckets} is the grid's group shape: {@code value, label, size, children}. */
    public record Graph(String collection, Axis x, Axis groupBy, List<Map<String, Object>> buckets) {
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
        if (def.filtered()) {
            throw new Unsupported("This graph has a filter Alt-ALM cannot read yet. Drawing it without the filter "
                    + "would show different numbers from ALM's.");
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
        try {
            return new Graph(collection, x, groupBy, grids.groups(project, collection, levels));
        } catch (IllegalArgumentException e) {
            // GridService refuses a field this project's metadata marks not groupable (probe 50) - a real limit.
            throw new Unsupported(e.getMessage());
        }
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
