package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.AlmRelation;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmQuery;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Turns an ALM collection read into the SPA's grid contract.
 *
 * <p>Columns come from field metadata every time rather than from a constant: field sets, labels and
 * list bindings are per-project customization (ADR 0005), so a grid built from a hardcoded column
 * list would be wrong on the first project that differs from the sandbox — which is now a live
 * concern, since P1 reads a project we did not configure.
 */
@Service
public class GridService {

    // The collection allowlist lives in AlmCollections — TreeService needs the same one, and a
    // security boundary copied into two places is one that will eventually differ between them.

    private final AlmEntityClient entities;
    private final AlmMetadataCatalog metadata;
    private final AlmAccessPolicy policy;

    public GridService(AlmEntityClient entities, AlmMetadataCatalog metadata, AlmAccessPolicy policy) {
        this.entities = entities;
        this.metadata = metadata;
        this.policy = policy;
    }

    /**
     * Reads one page and shapes it for the SPA.
     *
     * @param sortField  optional field to sort by
     * @param descending direction for {@code sortField}
     */
    public GridDto.Grid grid(AlmProjectRef project, String collection, int pageSize, int startIndex,
                             String sortField, boolean descending) {
        return grid(project, collection, pageSize, startIndex, sortField, descending, Map.of());
    }

    /**
     * Reads one page with filters applied.
     *
     * @param filters field name → literal value, ANDed together. Values go through
     *                {@link AlmQuery#filter}, which <strong>refuses</strong> values containing
     *                {@code ; [ ] }} rather than inventing an escaping scheme ALM does not document
     *                (api-ref §4.1). That refusal surfaces here as a 400 rather than as a filter
     *                that silently matches the wrong rows
     */
    public GridDto.Grid grid(AlmProjectRef project, String collection, int pageSize, int startIndex,
                             String sortField, boolean descending, Map<String, String> filters) {

        // Metadata for THIS project, not the credentialed one — see AlmMetadataCatalog.
        List<FieldDescriptor> fields = metadata.fields(project, entityOf(collection));
        List<GridDto.Column> columns = fields.stream()
                .map(GridDto.Column::of)
                .toList();

        AlmQuery query = AlmQuery.none().pageSize(pageSize).startIndex(startIndex);

        if (filters != null && !filters.isEmpty()) {
            // Validate against THIS project's metadata before building the query. Two reasons:
            // an unknown field produces a 404 whose message is indistinguishable from a malformed
            // separator (probe 17), and rejecting it here names the actual problem.
            var known = fields.stream().map(FieldDescriptor::name).collect(java.util.stream.Collectors.toSet());
            for (var entry : filters.entrySet()) {
                int dot = entry.getKey().indexOf('.');
                if (dot > 0) {
                    checkCrossFilter(project, collection, entry.getKey().substring(0, dot),
                            entry.getKey().substring(dot + 1), entry.getValue());
                } else if (!known.contains(entry.getKey())) {
                    throw new IllegalArgumentException(
                            "unknown filter field '" + entry.getKey() + "' for " + collection
                                    + " in this project — field sets are per-project customization, "
                                    + "so check this project's metadata rather than assuming");
                }
                query = query.filter(entry.getKey(), entry.getValue());
            }
        }

        if (sortField != null && !sortField.isBlank()) {
            // Same check as the filters, and for a sharper reason: probe 17 showed that a bad
            // order-by field and a bad order-by *separator* produce the identical server error
            // ("not existing field"), so the server cannot tell the caller which mistake was made.
            // Validating here means an unknown column says so instead of arriving as a mystery 404.
            if (fields.stream().noneMatch(f -> f.name().equals(sortField))) {
                throw new IllegalArgumentException(
                        "unknown sort field '" + sortField + "' for " + collection + " in this project");
            }
            // Semicolon-separated on the wire (probe 17) — AlmQuery owns that detail.
            query = descending ? query.orderByDescending(sortField) : query.orderBy(sortField);
        }

        AlmEntityPage page = entities.page(project, collection, query);

        List<GridDto.Row> rows = new ArrayList<>(page.entities().size());
        for (AlmEntityPage.AlmEntity e : page.entities()) {
            Map<String, List<String>> values = new LinkedHashMap<>(e.fields());
            rows.add(new GridDto.Row(
                    e.id().orElse(""),
                    values,
                    e.childrenCount(),
                    e.isError() ? e.errorMessage() : null));
        }

        // "A full page probably means more rows" — evidence, not proof, because the clamp question
        // (Q45) is unresolved. The DTO field is named mayHaveMore for exactly that reason.
        boolean mayHaveMore = rows.size() >= pageSize && pageSize > 0;

        return new GridDto.Grid(collection, policy.isWritable(project) && !AlmCollections.isReadOnlyModule(collection),
                columns, rows,
                new GridDto.Page(rows.size(), page.totalResults(), mayHaveMore));
    }

    /**
     * One entity by id, with its columns — the detail pane's read.
     *
     * <p>Fetched as a filtered collection read rather than {@code GET {collection}/{id}} for a
     * probe-backed reason: on a single-entity GET, Core's {@code fields} parameter is a
     * <strong>no-op</strong> (api-ref §4.3), so there is no way to ask for a projection, and the
     * envelope differs from the collection form. Reading {@code {id[N]}} keeps one parser, one
     * envelope shape, and one code path.
     *
     * @return the row, or empty when no such id exists in this project
     */
    public java.util.Optional<GridDto.Grid> detail(AlmProjectRef project, String collection, String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id is required");
        }
        GridDto.Grid grid = grid(project, collection, 2, 1, null, false, Map.of("id", id));

        if (grid.rows().isEmpty()) {
            return java.util.Optional.empty();
        }
        if (grid.rows().size() > 1) {
            // ids are unique per collection; more than one row means the filter did not mean what
            // we think it means, and returning the first would hide that.
            throw new IllegalStateException(
                    "filtering " + collection + " by id returned " + grid.rows().size()
                            + " rows — the id filter is not behaving as a unique lookup");
        }
        return java.util.Optional.of(narrowToType(project, collection, grid));
    }

    /**
     * Group counts for one field, validated against this project's metadata first.
     *
     * <p>{@code displayValue} falls back to the raw value when ALM has nothing to resolve against —
     * a plain string field groups with a null {@code ReferenceValue} (probe 15 §15.2), and rendering
     * the literal text "null" as a group heading is the obvious way to get that wrong.
     */
    public List<Map<String, Object>> groups(AlmProjectRef project, String collection, String field) {
        return groups(project, collection, field, null);
    }

    /** As {@link #groups(AlmProjectRef, String, String)}, counting only the rows {@code filter} selects (probe 62). */
    public List<Map<String, Object>> groups(AlmProjectRef project, String collection, String field,
                                            ai.surgeone.altalm.bff.alm.read.AlmQuery filter) {
        // Up to three comma-separated fields, nested (#157, probe 47) — what ALM's own Group tab offers.
        List<String> levels = java.util.Arrays.stream(field == null ? new String[0] : field.split(",", -1))
                .map(String::trim)
                .toList();
        if (levels.isEmpty() || levels.size() > MAX_GROUP_LEVELS || levels.stream().anyMatch(String::isEmpty)) {
            throw new IllegalArgumentException("group by one to " + MAX_GROUP_LEVELS
                    + " comma-separated fields, got '" + field + "'");
        }
        if (levels.stream().distinct().count() != levels.size()) {
            throw new IllegalArgumentException("a field can be grouped on only once: '" + field + "'");
        }
        List<FieldDescriptor> fields = metadata.fields(project, entityOf(collection));
        for (String level : levels) {
            FieldDescriptor f = level.contains(".") ? relatedGroupField(project, collection, level)
                    : fields.stream().filter(d -> d.name().equals(level)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "unknown group-by field '" + level + "' for " + collection + " in this project"));
            // Probe 50: ALM answers a group-by on a field its metadata marks non-Groupable with HTTP 500 (8 of 8
            // fields checked, both ways) - refuse it here instead of retrying a 5xx into a 502.
            if (!f.groupable()) {
                throw new IllegalArgumentException(
                        "'" + level + "' cannot be grouped on: this project's metadata marks it not groupable");
            }
        }

        return toBuckets(entities.groups(project, collection, levels, filter));
    }

    /**
     * A related record's field as a group-by level, {@code <alias>.<field>} - probe 63: {@code test-instances/groups/
     * test.owner} is 200, a made-up alias or field a clean 400. The alias must be one {@link #crossFilters} offers
     * (unique, one far entity, a module the BFF reads), and the field one of that entity's own.
     */
    private FieldDescriptor relatedGroupField(AlmProjectRef project, String collection, String level) {
        int dot = level.indexOf('.');
        String alias = level.substring(0, dot);
        String name = level.substring(dot + 1);
        GridDto.CrossFilter related = crossFilters(project, collection).stream()
                .filter(c -> c.alias().equals(alias)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("'" + alias + "' is not a related record " + collection
                        + " can be grouped through in this project"));
        return metadata.fields(project, related.targetEntity()).stream().filter(d -> d.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown group-by field '" + name + "' on "
                        + related.targetEntity() + " in this project"));
    }

    /** ALM's own Group tab nests three deep; probe 47 verified exactly three against ground truth. */
    static final int MAX_GROUP_LEVELS = 3;

    /**
     * Groups as the SPA reads them, nested under {@code children}.
     *
     * <p>{@code drill} is the filter value that selects exactly one group's rows, verified per level
     * against {@code size} (probe 47 g): the group's own value, or {@code ""} for an empty one. ⚠️ Not
     * ALM's {@code Expression}: that comes back <em>already quoted</em> ({@code "No Run"}), which the
     * query builder would quote again, and on a nested group with an empty value it is blank.
     * ⚠️ {@code ""} is a real "is empty" test, not "anything": on {@code type-id}, which no
     * requirement leaves empty, it matches 0 rows. Empty-value groups ALM labels {@code N/A} carry
     * {@code N/A} as their value, and {@code status[N/A]} selects them (48 of 48).
     */
    private static List<Map<String, Object>> toBuckets(List<ai.surgeone.altalm.bff.alm.read.AlmGroup> groups) {
        return groups.stream()
                .map(g -> {
                    String value = g.value() == null ? "" : g.value();
                    Map<String, Object> bucket = new LinkedHashMap<>();
                    bucket.put("value", value);
                    bucket.put("label", g.displayValue() != null ? g.displayValue()
                            : (value.isEmpty() ? "(none)" : value));
                    // A real count, unlike TotalResults elsewhere in this API.
                    bucket.put("size", g.size());
                    bucket.put("expression", g.expression() == null ? "" : g.expression());
                    bucket.put("drill", value.isEmpty() ? "\"\"" : value);
                    bucket.put("children", toBuckets(g.subGroups() == null ? List.of() : g.subGroups()));
                    return bucket;
                })
                .toList();
    }

    /**
     * Re-describes a record's columns using its own <em>subtype</em>'s field set, when it has one.
     *
     * <p>A subtype omits fields that do not apply to it — a Folder or Group requirement has no
     * {@code status} and no {@code req-type} — so the entity-level set puts a Direct Cover Status on
     * a folder, which the stock client would not. The values are untouched; only the column list
     * narrows, which is exactly the claim being corrected: the field does not exist for this kind of
     * record.
     *
     * <p>⚠️ Gated on the record actually carrying a {@code type-id}, and that gate is doing real
     * work. Probe 25 found only {@code requirement} has subtypes at all — and {@code defect}'s types
     * endpoint returns <strong>HTTP 500</strong>, so asking unconditionally would fire a failing
     * upstream request on every defect opened, forever, since a failed metadata load is deliberately
     * not cached.
     */
    private GridDto.Grid narrowToType(AlmProjectRef project, String collection, GridDto.Grid grid) {
        List<String> typeIds = grid.rows().getFirst().values().get("type-id");
        if (typeIds == null || typeIds.isEmpty() || typeIds.getFirst() == null
                || typeIds.getFirst().isBlank()) {
            return grid;
        }
        List<FieldDescriptor> typeFields =
                metadata.fields(project, entityOf(collection), typeIds.getFirst());
        java.util.Set<String> keep = typeFields.stream()
                .map(FieldDescriptor::name)
                .collect(java.util.stream.Collectors.toSet());
        List<GridDto.Column> narrowed = grid.columns().stream()
                .filter(c -> keep.contains(c.name()))
                .toList();
        // If the per-type read fell back to the entity-level set, this is a no-op rather than a
        // second, redundant object.
        return narrowed.size() == grid.columns().size()
                ? grid
                : new GridDto.Grid(grid.collection(), grid.writable(), narrowed, grid.rows(),
                        grid.page());
    }

    /**
     * This project's lookup lists, shaped for the SPA.
     *
     * <p>Keyed by id as a string because JSON object keys are strings; the SPA joins on a column's
     * {@code listId}. ⚠️ Instance-specific ids — a list id means nothing outside its project
     * (ADR 0005), so the SPA must never cache these across a project switch.
     */
    public Map<String, Object> lists(AlmProjectRef project) {
        Map<String, Object> out = new LinkedHashMap<>();
        metadata.lists(project).forEach((id, list) -> out.put(String.valueOf(id), Map.of(
                "name", list.name(),
                "values", list.values())));
        return out;
    }

    /**
     * The values a field permits, whichever of the three mechanisms supplies them.
     *
     * <p><strong>The point of this method is that the caller does not have to know which one.</strong>
     * "A field with choices" is three unrelated routes — a bound lookup list, a reference to another
     * entity collection, or the subtype endpoint — and a UI that had to branch on them would get it
     * wrong for {@code type-id}, which looks like a lookup and is not.
     *
     * <p>⚠️ Returns an <strong>empty list</strong> for a field with no choices AND for one whose
     * choices cannot be read. The caller cannot distinguish them, deliberately: both mean "do not
     * constrain this field", and a UI that rendered an empty dropdown for the second would make the
     * field impossible to fill.
     *
     * @return {@code [{value, label}]} — {@code value} is what a write must send, which for an
     *         entity reference is an <strong>id</strong> and not the label beside it
     */
    public Map<String, List<Map<String, String>>> choices(AlmProjectRef project, String collection) {
        String entity = entityOf(collection);
        Map<String, List<Map<String, String>>> out = new LinkedHashMap<>();
        // Referenced-entity reads memoized for this request: two fields pointing at the same
        // collection cost one query, not two. Request-scoped rather than cached longer, because
        // these are ROWS - a release added a moment ago should appear in the next editor opened.
        Map<String, List<Map<String, String>>> byReferencedEntity = new LinkedHashMap<>();
        // Resolved per COLLECTION rather than per field, and that is not a micro-optimisation: a
        // requirement has 27 lookup fields plus 3 references, so a per-field endpoint would mean 30
        // requests to open one editor. Lists and subtypes are cached after the first upstream call,
        // and the entity queries are one per distinct referenced entity (two, here) rather than one
        // per field.
        for (FieldDescriptor f : metadata.fields(project, entity)) {
            if (f.choiceSource() == FieldDescriptor.ChoiceSource.NONE) {
                continue;
            }
            List<Map<String, String>> choices = f.choiceSource() == FieldDescriptor.ChoiceSource.ENTITY
                    ? byReferencedEntity.computeIfAbsent(f.referencedEntity(),
                            e -> entityChoices(project, e))
                    : choicesFor(project, entity, f);
            // An empty result is omitted rather than sent as []. Both mean "do not constrain", and
            // omitting keeps the payload to the fields that actually offer something.
            if (!choices.isEmpty()) {
                out.put(f.name(), choices);
            }
        }
        return out;
    }

    private List<Map<String, String>> choicesFor(AlmProjectRef project, String entity,
                                                 FieldDescriptor descriptor) {
        return switch (descriptor.choiceSource()) {
            case LIST -> metadata.list(project, descriptor.listId())
                    .map(l -> l.values().stream()
                            .map(v -> Map.of("value", v, "label", v))
                            .toList())
                    .orElseGet(List::of);
            case SUBTYPE -> metadata.types(project, entity).stream()
                    .map(t -> Map.of("value", t.id(), "label", t.name()))
                    .toList();
            // Reached only if a caller bypasses the memoization above; kept so this method stays
            // correct on its own terms rather than depending on its one call site.
            case ENTITY -> entityChoices(project, descriptor.referencedEntity());
            case NONE -> List.of();
        };
    }


    /**
     * Rows of a referenced collection, as id/name pairs.
     *
     * <p>⚠️ Capped, and the cap is reported by being silent about it rather than by truncating
     * invisibly — see the note below. A release list is small; this is not a general entity browser
     * and must not become one.
     */
    private List<Map<String, String>> entityChoices(AlmProjectRef project, String referencedEntity) {
        Optional<String> referencedCollection = AlmCollections.moduleOf(referencedEntity);
        if (referencedCollection.isEmpty()) {
            // The reference points at something this build cannot read — a component, say. Empty
            // means "no constraint", which is the honest answer rather than a half-populated list.
            return List.of();
        }
        try {
            return entities.page(project, referencedCollection.get(),
                            AlmQuery.none().fields("id", "name").pageSize(CHOICE_CAP).orderBy("name"))
                    .entities().stream()
                    .map(e -> Map.of(
                            "value", e.id().orElse(""),
                            "label", e.first("name").orElse(e.id().orElse(""))))
                    .filter(m -> !m.get("value").isEmpty())
                    .toList();
        } catch (RuntimeException e) {
            // Same rule as everywhere else in this feature: a read that failed constrains nothing.
            return List.of();
        }
    }

    /**
     * How many rows a reference dropdown will offer.
     *
     * <p>Not 2,000 (the server maximum): a select with two thousand options is not a control anyone
     * can use, and a project with more releases than this needs a search field rather than a longer
     * list. Deliberately small enough that hitting it means "build the better control", not "raise
     * the number".
     */
    private static final int CHOICE_CAP = 200;

    /**
     * A cross-filter clause, {@code <alias>.<field>[value]} (#155): filters this collection by a related
     * record's field — {@code requirements} by {@code test.id}, say.
     *
     * <p>Probe 45 verified the grammar against link-table ground truth. What is checked here, and why:
     * <ul>
     *   <li>the alias must be a {@code Unique: true} target alias of one of this entity's relations —
     *       a non-unique one is an HTTP 500 "Illegal alias ... ambiguous", which the read path would
     *       otherwise retry as if it were transient;
     *   <li>the field must exist on the relation's target entity in THIS project (same reason as an
     *       own-field filter: an unknown one is a 404 indistinguishable from a malformed query);
     *   <li>{@code <alias>.inclusive-filter} is ALM's exclusion switch, not a field: only {@code false}
     *       means anything (probe 45 d: it returns exactly the rows the alias's other clauses exclude).
     * </ul>
     */
    /**
     * The relation aliases this collection's grid can be filtered through, with the fields of the
     * record at the other end (#155) — what the filter panel's "Related" picker offers.
     *
     * <p>Built from the same rule {@link #checkCrossFilter} applies, so everything listed here is
     * accepted there. An alias whose far end's metadata cannot be read is left out rather than
     * failing the list: the panel's own field filters must not depend on another entity's metadata.
     * Ordered by alias, so the picker does not reshuffle between loads.
     *
     * <p>⚠️ Curated, because metadata alone offers far too much: the sandbox's requirement lists
     * <strong>33</strong> unique aliases, including one spelled {@code -}, attachments, comments and
     * the link tables themselves (2026-12-01, live). Kept: an alias that is a plain word, whose far end
     * is a record a user browses (a module entity). And {@code connected-to-X} is dropped when an alias
     * {@code X} reaches the same entity — probe 45 a1/a2 found the two return identical rows.
     *
     * <p>⚠️ And a record type's <strong>containment of itself</strong> is dropped: on the sandbox
     * {@code contains-requirement} and {@code contained-in-requirement} (the requirement tree) answer
     * HTTP 5xx, while every other offered alias across eight modules was accepted, including
     * {@code test-folder} containment from a test (2026-12-01, live, GET-only through the BFF).
     */
    public List<GridDto.CrossFilter> crossFilters(AlmProjectRef project, String collection) {
        String entity = entityOf(collection);
        Map<String, java.util.Set<String>> targets = new java.util.TreeMap<>();
        Map<String, String> labels = new java.util.HashMap<>();
        java.util.Set<String> selfContained = new java.util.HashSet<>();
        for (AlmRelation r : metadata.relations(project, entity)) {
            boolean selfContainment = AlmRelation.TYPE_CONTAINMENT.equals(r.type())
                    && r.sourceEntity().equals(r.targetEntity());
            for (String alias : r.uniqueAliases()) {
                if (selfContainment) {
                    selfContained.add(alias);
                }
                targets.computeIfAbsent(alias, a -> new java.util.LinkedHashSet<>()).add(r.targetEntity());
                if (!r.label().isBlank()) {
                    labels.putIfAbsent(alias, r.label());
                }
            }
        }
        List<GridDto.CrossFilter> out = new ArrayList<>();
        for (var e : targets.entrySet()) {
            if (e.getValue().size() != 1 || !e.getKey().matches("[a-z][a-z0-9-]*")
                    || selfContained.contains(e.getKey())) {
                continue;
            }
            String target = e.getValue().iterator().next();
            if (AlmCollections.moduleOf(target).isEmpty()) {
                continue;
            }
            if (e.getKey().equals("connected-to-" + target) && targets.containsKey(target)
                    && targets.get(target).equals(e.getValue())) {
                continue;
            }
            List<FieldDescriptor> far;
            try {
                far = metadata.fields(project, target);
            } catch (RuntimeException unreadable) {
                continue;
            }
            out.add(new GridDto.CrossFilter(e.getKey(), labels.getOrDefault(e.getKey(), ""), target,
                    far.stream().map(GridDto.Column::of).toList()));
        }
        return out;
    }

    private void checkCrossFilter(AlmProjectRef project, String collection, String alias, String field,
                                  String value) {
        String entity = entityOf(collection);
        List<AlmRelation> matching = metadata.relations(project, entity).stream()
                .filter(r -> r.uniqueAliases().contains(alias))
                .toList();
        if (matching.isEmpty()) {
            throw new IllegalArgumentException("'" + alias + "' is not a cross-filter alias of " + entity
                    + " in this project — only an alias the relation metadata marks unique is accepted, "
                    + "because ALM refuses an ambiguous one");
        }
        if (matching.stream().map(AlmRelation::targetEntity).distinct().count() > 1) {
            throw new IllegalArgumentException("'" + alias + "' names more than one related entity of "
                    + entity + "; it cannot be used as a cross-filter");
        }
        if ("inclusive-filter".equals(field)) {
            if (!"false".equals(value)) {
                throw new IllegalArgumentException(alias + ".inclusive-filter only takes 'false' (exclusion)");
            }
            return;
        }
        String target = matching.getFirst().targetEntity();
        boolean known = metadata.fields(project, target).stream().anyMatch(f -> f.name().equals(field));
        if (!known) {
            throw new IllegalArgumentException("unknown field '" + field + "' on " + target
                    + " (the far end of '" + alias + "') in this project");
        }
    }

    private static String entityOf(String collection) {
        return AlmCollections.entityOf(collection);
    }
}
