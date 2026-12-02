package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmUser;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.metadata.AlmList;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.MetadataUnavailableException;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.read.AlmTreeRoots;
import ai.surgeone.altalm.bff.api.LinkShapes;
import ai.surgeone.altalm.bff.api.TabDto;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Reads, strictly, everything a plan is resolved against — and refuses rather than degrade.
 *
 * <p>The UI's metadata reads are lenient on purpose: a list that fails to load means "no
 * constraint", because an editor that refuses every value is an outage. For the generator that
 * leniency is a hazard. A plan resolved against a silently empty subtype set is not a smaller plan,
 * it is a <em>different</em> plan, and it would be written. So every read here is a strict one, and
 * every failure is a {@link Refusal} naming which read failed.
 *
 * <p><strong>Order matters, and the first step is the point.</strong> {@link GeneratorGate#requirePlannable}
 * runs before anything else, so a refused project costs <em>zero</em> ALM calls — not even a
 * metadata read (acceptance criterion 1, {@code ProjectContextLoaderTest}). Then the project's
 * cached metadata is invalidated, so a preview never resolves against customization that changed
 * since the UI last looked; that costs about fifteen GETs per preview, which an operator action can
 * afford (build plan S2, risks).
 *
 * <p><strong>Why it holds {@link LinkShapes} and not {@code LinkService}.</strong> The coverage link
 * shape is derived from relation metadata (ADR 0005) and {@code LinkService.shapeFor} is where that
 * lived. But {@code LinkService} also writes, and only the future {@code GeneratorWriter} may hold a
 * write-capable service ({@code GeneratorIsGatedTest}). {@code LinkShapes} is the same selection over
 * {@code TabService} alone — read-only by construction, not by convention.
 */
@Component
public class ProjectContextLoader {

    static final String REQUIREMENTS = GenEntity.REQUIREMENT.collection();
    static final String TEST_FOLDERS = GenEntity.TEST_FOLDER.collection();
    static final String TESTS = GenEntity.TEST.collection();
    static final String COVERAGES = GenEntity.REQ_COVERAGE.collection();
    static final String RELEASE_FOLDERS = GenEntity.RELEASE_FOLDER.collection();
    static final String TRACES = GenEntity.REQ_TRACE.collection();
    /** The owner end of a forward trace: ALM's traceability offers both directions (LinkServiceTest). */
    static final String TRACE_OWNER_FIELD = "from-req-id";
    static final String DEFECTS = GenEntity.DEFECT.collection();
    static final String DEFECT_LINKS = GenEntity.DEFECT_LINK.collection();
    /**
     * A defect link written from the defect: the defect at the FIRST endpoint, and the discriminator
     * describing the far end (TabServiceTest, probe 38) — the spelling probe 44 created rows with.
     */
    static final String DEFECT_LINK_OWNER_FIELD = "first-endpoint-id";
    /** The far ends a generated defect may link to: records P4a creates (no test-set, no test-config). */
    static final List<String> DEFECT_LINK_TARGETS = List.of(DEFECTS, REQUIREMENTS, TESTS);

    private final AlmMetadataCatalog catalog;
    private final AlmEntityClient entities;
    private final LinkShapes links;
    private final GeneratorGate gate;

    public ProjectContextLoader(AlmMetadataCatalog catalog, AlmEntityClient entities,
                                LinkShapes links, GeneratorGate gate) {
        this.catalog = catalog;
        this.entities = entities;
        this.links = links;
        this.gate = gate;
    }

    /**
     * @throws GeneratorRefusedException NOT_ALLOWLISTED / NOT_ENROLLED / NON_SANDBOX before any
     *                                   read; ROOT_UNRESOLVED or METADATA_UNAVAILABLE after one
     */
    public ProjectContext load(AlmProjectRef project) {
        gate.requirePlannable(project);
        catalog.invalidate(project);
        String who = project.pseudonym();
        List<String> unverified = new ArrayList<>();

        // Roots through the existing discovery, which asks {parent-id[-1]} first and falls back to
        // {parent-id[0]}. Never a raw query of either: probe 42 found test-folders answers NOTHING
        // for -1 and needs the fallback, and {parent-id[0]} alone is how the Recycle-Bin-as-root bug
        // happened (probe 15).
        AlmTreeRoots roots = entities.treeRoots(project);
        Map<String, String> rootIds = new TreeMap<>();
        for (String tree : List.of(REQUIREMENTS, TEST_FOLDERS, RELEASE_FOLDERS)) {
            rootIds.put(tree, rootOf(roots, tree, who));
        }
        // P4b: optional, and only a "not found" is tolerated - a transient failure (a dead session, a 5xx)
        // still fails the load like every other root, so it is never mistaken for "this project has none".
        // A plan WITH test sets is refused at resolve time when the root is absent (PlanResolver).
        try {
            rootIds.put(ProjectContext.TEST_SET_FOLDERS, rootOf(roots, ProjectContext.TEST_SET_FOLDERS, who));
        } catch (GeneratorRefusedException e) {
            // AlmTreeRoots#resolve answers "no single root" with an IllegalStateException; anything else
            // (a transport failure, a non-numeric id) is not "absent" and is rethrown.
            if (!(e.getCause() instanceof IllegalStateException)) {
                throw e;
            }
        }

        List<AlmEntityType> requirementTypes = types(project, "requirement", who);
        if (requirementTypes.isEmpty()) {
            // A 200 that lists no requirement subtypes is implausible (every project has at least
            // Undefined) and resolving against it would plan type-less requirements.
            throw new GeneratorRefusedException(Refusal.Code.METADATA_UNAVAILABLE,
                    who + " lists no requirement subtypes; refusing to plan requirements without one");
        }
        if (requirementTypes.stream().noneMatch(t -> t.hasDirectCoverage().orElse(false))) {
            throw new GeneratorRefusedException(Refusal.Code.METADATA_UNAVAILABLE,
                    who + " has no requirement subtype marked has-direct-coverage=Y, so no generated "
                            + "requirement could carry the coverage the plan asks for");
        }

        List<AlmEntityType> testTypes = types(project, "test", who);
        if (testTypes.isEmpty()) {
            // NOT a refusal: probe 4's create body sends subtype-id MANUAL and commits, so a project
            // that lists no test subtypes can still be planned — the subtype just goes unchecked.
            unverified.add("this project lists no test subtypes, so the plan's test subtype is sent "
                    + "without being checked against the project (probe 4 verified MANUAL on the sandbox)");
        }

        Map<Integer, AlmList> lists;
        try {
            lists = catalog.listsStrict(project);
        } catch (MetadataUnavailableException e) {
            throw new GeneratorRefusedException(Refusal.Code.METADATA_UNAVAILABLE,
                    "could not read the lookup lists of " + who, e);
        }

        TabDto.Link coverage;
        try {
            coverage = links.shapeFor(project, REQUIREMENTS, COVERAGES, TESTS, null);
        } catch (RuntimeException e) {
            // Zero matches, two matches, or the relation read itself failing: in every case there is
            // no single metadata-derived shape to write coverage through, and a hand-built one is
            // exactly what ADR 0005 rules out.
            throw new GeneratorRefusedException(Refusal.Code.METADATA_UNAVAILABLE,
                    who + " offers no single requirement-coverage link shape from requirements to tests", e);
        }

        Map<String, TabDto.Link> shapes = new TreeMap<>();
        shapes.put(COVERAGES, coverage);
        try {
            // Forward traceability only (from-req-id owns the row): the resolver writes edges from a
            // lower key to a higher one, so one direction is all a run needs.
            shapes.put(TRACES, links.shapeFor(project, REQUIREMENTS, TRACES, REQUIREMENTS, TRACE_OWNER_FIELD));
        } catch (RuntimeException e) {
            // NOT a refusal, unlike coverage: a run without traces is a whole run, and a project whose
            // traceability metadata cannot be read should still be able to generate everything else.
            // A plan that asks for traces gets a problem in its preview instead.
            unverified.add("no single requirement-to-requirement traceability shape could be derived "
                    + "for " + who + ", so this project's runs plan no req-traces");
        }

        for (String target : DEFECT_LINK_TARGETS) {
            try {
                TabDto.Link shape = links.shapeFor(project, DEFECTS, DEFECT_LINKS, target, DEFECT_LINK_OWNER_FIELD);
                if (shape == null) {
                    throw new IllegalArgumentException("no shape");
                }
                shapes.put(ProjectContext.defectLinkKey(target), shape);
            } catch (RuntimeException e) {
                // Like traces: a run without defect links is still a run.
                unverified.add("no single defect-link shape towards " + target + " could be derived for "
                        + who + ", so this project's runs link no defect to " + target);
            }
        }

        // P6 (probe 54): a defect may link to a run. Loaded quietly - no unverified note at load time, because
        // that list is fingerprinted and every run planned before this would then refuse to resume. The
        // resolver says so instead, and only for a plan that would use it.
        try {
            TabDto.Link runShape = links.shapeFor(project, DEFECTS, DEFECT_LINKS, ProjectContext.RUNS,
                    DEFECT_LINK_OWNER_FIELD);
            if (runShape != null) {
                shapes.put(ProjectContext.defectLinkKey(ProjectContext.RUNS), runShape);
            }
        } catch (RuntimeException e) {
            // absent: failed runs get no defect, and the resolver says why
        }

        List<String> users;
        try {
            users = catalog.usersStrict(project).stream()
                    .filter(AlmUser::active)
                    .map(AlmUser::name)
                    .toList();
        } catch (MetadataUnavailableException e) {
            throw new GeneratorRefusedException(Refusal.Code.METADATA_UNAVAILABLE,
                    "could not read the users of " + who, e);
        }
        if (users.isEmpty()) {
            // Not a refusal here: a run without defects needs no user. A plan WITH defects gets a
            // problem in its preview, because detected-by is required and must never be invented.
            unverified.add(who + " lists no active user, so no defect can be planned (detected-by "
                    + "must be a real user)");
        }

        Map<String, ProjectContext.LookupField> defectLookups = new TreeMap<>();
        try {
            for (FieldDescriptor f : catalog.fields(project, GenEntity.DEFECT.entity())) {
                if (f.type() == AlmFieldType.LOOKUP_LIST) {
                    defectLookups.put(f.name(), new ProjectContext.LookupField(f.listId(), f.required()));
                }
            }
        } catch (RuntimeException e) {
            throw new GeneratorRefusedException(Refusal.Code.METADATA_UNAVAILABLE,
                    "could not read the defect fields of " + who, e);
        }

        return ProjectContext.of(project, rootIds, requirementTypes, testTypes, lists, shapes, unverified,
                users, defectLookups);
    }

    private List<AlmEntityType> types(AlmProjectRef project, String entity, String who) {
        try {
            return catalog.typesStrict(project, entity);
        } catch (MetadataUnavailableException e) {
            throw new GeneratorRefusedException(Refusal.Code.METADATA_UNAVAILABLE,
                    "could not read the " + entity + " subtypes of " + who, e);
        }
    }

    /**
     * One tree's root id. Any failure — ambiguity ({@link IllegalStateException}) or a failed read —
     * is ROOT_UNRESOLVED: a run with no known root has nowhere to put its first row.
     *
     * <p>⚠️ The id is also checked to be a real row id. {@code -1} is the sentinel <em>above</em> the
     * requirement root, not a row, and a child posted against it 500s (probe 27) — which the write
     * path would report as UNKNOWN rather than as the knowable refusal it is.
     */
    private static String rootOf(AlmTreeRoots roots, String tree, String who) {
        String id;
        try {
            id = roots.resolve(tree).id();
        } catch (RuntimeException e) {
            throw new GeneratorRefusedException(Refusal.Code.ROOT_UNRESOLVED,
                    "could not resolve the " + tree + " root of " + who, e);
        }
        if (id == null || id.isEmpty() || !id.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new GeneratorRefusedException(Refusal.Code.ROOT_UNRESOLVED,
                    "the " + tree + " root of " + who + " is not a record id");
        }
        return id;
    }
}
