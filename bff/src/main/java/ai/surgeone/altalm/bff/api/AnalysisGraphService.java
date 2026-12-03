package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import ai.surgeone.altalm.bff.alm.read.AlmReadRetry;
import ai.surgeone.altalm.bff.ota.OtaSidecarClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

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

    /**
     * {@code buckets} is the grid's group shape: {@code value, label, size, children}. {@code note} says how what is
     * drawn differs from ALM's own rendering, when it does - null when it does not.
     */
    public record Graph(String collection, Axis x, Axis groupBy, List<AppliedFilter> filters,
                        List<Map<String, Object>> buckets, String note) {
        public Graph(String collection, Axis x, Axis groupBy, List<AppliedFilter> filters,
                     List<Map<String, Object>> buckets) {
            this(collection, x, groupBy, filters, buckets, null);
        }
    }

    public static final class Unsupported extends RuntimeException {
        Unsupported(String reason) {
            super(reason);
        }
    }

    private final AnalysisService analysis;
    private final AlmMetadataCatalog metadata;
    private final GridService grids;
    private final OtaSidecarClient ota;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public AnalysisGraphService(AnalysisService analysis, AlmMetadataCatalog metadata, GridService grids,
                                OtaSidecarClient ota) {
        this.analysis = analysis;
        this.metadata = metadata;
        this.grids = grids;
        this.ota = ota;
    }

    /** @throws NoSuchElementException when the item does not exist */
    public Graph draw(AlmProjectRef project, String id) {
        AnalysisService.Detail detail = analysis.detail(project, id).orElseThrow();
        AnalysisService.Item item = detail.item();
        if ("AgeGraph".equals(item.subType())) {
            return age(project, item, detail.graph());
        }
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
        Resolver resolve = new Resolver(project, collection, fields);
        Axis x = resolve.axis(def.xAxisField(), "counts by");
        Axis groupBy = def.groupByField() == null ? null : resolve.axis(def.groupByField(), "counts by");
        String levels = groupBy == null || groupBy.name().equals(x.name()) ? x.name() : x.name() + "," + groupBy.name();
        List<AppliedFilter> applied = new java.util.ArrayList<>();
        AlmQuery query = filterOf(resolve, def.filter(), applied);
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

    /** ALM's age-grouping presets (probe 65 definitions; the help's "Group at 1 Week" ... "Group at 1 Year"). */
    private static final Map<String, String> AGE_GROUPING = Map.of(
            "OneWeek", "at 1 week", "OneMonth", "at 1 month", "SixMonth", "at 6 months", "OneYear", "at 1 year");

    /**
     * A defect Age graph, computed by ALM itself: the OTA sidecar runs {@code BugFactory.BuildAgeGraph} (probe 66), so
     * every number is ALM's. Rows are the age periods ALM names ("2D", "3W", "4M"); columns the group-by values.
     *
     * <p>⚠️ ALM's server returns the UNGROUPED periods whatever the definition's {@code AgeGrouping} - setting it on
     * an OTA graph definition changed nothing (probe 66), so ALM's client regroups them. Where ALM's period names fall
     * against a "1 month" boundary is not documented, so Alt-ALM does not regroup: it draws the periods and says so.
     */
    private Graph age(AlmProjectRef project, AnalysisService.Item item, AnalysisService.GraphDefinition def) {
        if (def == null) {
            throw new Unsupported("This graph's definition could not be read.");
        }
        if (def.sumOfField() != null) {
            throw new Unsupported("This graph adds up a field rather than counting records; Alt-ALM draws counts only.");
        }
        if (!"defect".equals(item.module())) {
            throw new Unsupported("Age graphs are about defects; this one names another record type.");
        }
        String maxAge = def.attribute("MaxAge");
        if (maxAge != null && !"0".equals(maxAge)) {
            throw new Unsupported("This age graph leaves out defects older than " + maxAge + " days, a limit Alt-ALM "
                    + "has not verified ALM applies when it builds the graph for us.");
        }
        if (!ota.configured()) {
            throw new Unsupported("ALM computes age graphs itself, through the OTA sidecar - which this server does "
                    + "not run.");
        }
        List<FieldDescriptor> fields = metadata.fields(project, "defect");
        Resolver resolve = new Resolver(project, "defects", fields);
        Axis groupBy = def.groupByField() == null ? null : ownAxis(resolve, def.groupByField(), "splits by");

        Map<String, String> where = new java.util.LinkedHashMap<>();
        List<AppliedFilter> applied = new java.util.ArrayList<>();
        List<FrecFilter.Condition> conditions;
        try {
            conditions = FrecFilter.conditions(def.filter());
        } catch (IllegalArgumentException e) {
            throw new Unsupported("This graph has a filter in a form Alt-ALM does not read. Drawing it without the "
                    + "filter would show different numbers from ALM's.");
        }
        for (FrecFilter.Condition c : conditions) {
            Axis field = ownAxis(resolve, c.column(), "filters on");
            String column = c.column().toUpperCase(java.util.Locale.ROOT);
            if (where.putIfAbsent(column, c.logicalFilter()) != null) {
                throw new Unsupported("This graph filters " + field.label() + " twice, which Alt-ALM does not combine.");
            }
            applied.add(new AppliedFilter(field.name(), field.label(), c.logicalFilter()));
        }

        OtaSidecarClient.Outcome outcome = ota.ageGraph(project,
                def.groupByField() == null ? null : def.groupByField().toUpperCase(java.util.Locale.ROOT), where);
        if (outcome.status() == 0) {
            throw new Unsupported("The OTA sidecar is not answering, so ALM cannot build this age graph.");
        }
        if (!outcome.ok()) {
            throw new Unsupported("ALM could not build this age graph over OTA.");
        }
        JsonNode body = MAPPER.readTree(outcome.body());
        List<String> columns = new java.util.ArrayList<>();
        body.path("columns").forEach(c -> columns.add(c.asString()));
        List<Map<String, Object>> buckets = new java.util.ArrayList<>();
        for (JsonNode row : body.path("rows")) {
            String period = row.path("name").asString();
            long size = 0;
            List<Map<String, Object>> children = new java.util.ArrayList<>();
            for (int c = 0; c < columns.size(); c++) {
                long n = row.path("cells").path(c).asLong();
                size += n;
                if (groupBy != null && n > 0) {
                    children.add(bucket(columns.get(c), n, List.of()));
                }
            }
            buckets.add(bucket(period, size, children));
        }
        String grouping = def.attribute("AgeGrouping");
        String note = grouping == null || "All".equals(grouping) ? null
                : "ALM groups this graph's ages " + AGE_GROUPING.getOrDefault(grouping, "in custom groups")
                        + "; these are the ungrouped age periods ALM computes, which Alt-ALM does not regroup.";
        return new Graph("defects", new Axis("age", "Age"), groupBy, List.copyOf(applied), buckets, note);
    }

    private static Map<String, Object> bucket(String value, long size, List<Map<String, Object>> children) {
        Map<String, Object> b = new java.util.LinkedHashMap<>();
        b.put("value", value);
        b.put("label", value);
        b.put("size", size);
        b.put("expression", "");
        b.put("drill", value);
        b.put("children", children);
        return b;
    }

    /** OTA filters and groups the defect table only: a related record's column is refused, not followed. */
    private static Axis ownAxis(Resolver resolve, String physical, String verb) {
        Axis a = resolve.axis(physical, verb);
        if (a.name().contains(".")) {
            throw new Unsupported("This age graph " + verb + " a related record's field, which ALM's age graph "
                    + "builder does not take from Alt-ALM.");
        }
        return a;
    }

    /** Characters that would let a filter value close its own clause and start another. */
    private static final String STRUCTURE = "[]{};";

    /**
     * The graph's own filter as a REST query, or null when it filters nothing. Every condition must be on one of
     * this record type's own fields and stay inside its brackets; anything else is refused, not dropped.
     */
    private static AlmQuery filterOf(Resolver resolve, String frec, List<AppliedFilter> applied) {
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
            Axis field = resolve.axis(c.column(), "filters on");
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

    /**
     * ALM stores a column by PHYSICAL name; the group-by and query take the logical one. A column that is not the
     * record's own is looked for one hop away, through the related-record aliases the grid's cross filter offers
     * (probe 63: {@code test-instances/groups/test.owner} counts by the TEST's owner - {@code TS_RESPONSIBLE}). Found
     * through more than one alias, it is refused: which record ALM meant is not ours to guess.
     */
    private final class Resolver {
        private final AlmProjectRef project;
        private final String collection;
        private final List<FieldDescriptor> own;
        private List<GridDto.CrossFilter> related;

        Resolver(AlmProjectRef project, String collection, List<FieldDescriptor> own) {
            this.project = project;
            this.collection = collection;
            this.own = own;
        }

        Axis axis(String physical, String verb) {
            java.util.Optional<FieldDescriptor> mine = byPhysical(own, physical);
            if (mine.isPresent()) {
                return new Axis(mine.get().name(), labelOf(mine.get()));
            }
            if (related == null) {
                related = grids.crossFilters(project, collection);
            }
            // alias -> (target entity, axis). Two aliases of ONE relation reach the same record (test-instance has both
            // `test` and `realized-by-test`, live): then the alias named after the entity is the canonical one.
            Map<String, String> targetOf = new java.util.LinkedHashMap<>();
            Map<String, Axis> found = new java.util.LinkedHashMap<>();
            for (GridDto.CrossFilter r : related) {
                List<FieldDescriptor> far;
                try {
                    far = metadata.fields(project, r.targetEntity());
                } catch (RuntimeException unreadable) {
                    continue;
                }
                byPhysical(far, physical).ifPresent(f -> {
                    targetOf.put(r.alias(), r.targetEntity());
                    found.put(r.alias(), new Axis(r.alias() + "." + f.name(), labelOf(f) + " ("
                            + r.targetEntity().replace('-', ' ') + ")"));
                });
            }
            if (found.size() == 1) {
                return found.values().iterator().next();
            }
            java.util.Set<String> entities = new java.util.HashSet<>(targetOf.values());
            if (entities.size() == 1 && found.containsKey(entities.iterator().next())) {
                return found.get(entities.iterator().next());
            }
            throw new Unsupported(found.isEmpty()
                    ? "This graph " + verb + " a column (" + physical + ") that is neither this record type's own "
                            + "field nor one of a related record's."
                    : "This graph " + verb + " a column (" + physical + ") that more than one related record has, "
                            + "and which one ALM means is not recorded.");
        }
    }

    private static java.util.Optional<FieldDescriptor> byPhysical(List<FieldDescriptor> fields, String physical) {
        return fields.stream()
                .filter(f -> f.physicalName() != null && f.physicalName().equalsIgnoreCase(physical))
                .findFirst();
    }

    private static String labelOf(FieldDescriptor f) {
        return f.label() == null || f.label().isBlank() ? f.name() : f.label();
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
