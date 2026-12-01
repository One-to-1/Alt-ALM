package ai.surgeone.altalm.bff.generator;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmList;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataParser;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.write.AlmWriteValidator;
import ai.surgeone.altalm.bff.api.TabDto;
import ai.surgeone.altalm.bff.generator.plan.GenerationPlan;
import ai.surgeone.altalm.bff.generator.plan.ResolvedRun;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Shared, offline inputs for the generator's plan tests: the masked project context and a validator
 * over the repo's captured field metadata. No server, no credentials.
 */
public final class GeneratorFixtures {

    private static final Path FIXTURES = Path.of("..", "tests", "fixtures");

    private GeneratorFixtures() {
    }

    /** The masked sandbox context from {@code generator/project-context-sandbox.json}. */
    public static ProjectContext sandboxContext() {
        return context(null);
    }

    /** The same context with a different test-subtype list (empty or otherwise). */
    public static ProjectContext sandboxContext(List<AlmEntityType> testTypesOverride) {
        return context(testTypesOverride);
    }

    private static ProjectContext context(List<AlmEntityType> testTypesOverride) {
        JsonNode root;
        try (InputStream in = GeneratorFixtures.class.getResourceAsStream("/generator/project-context-sandbox.json")) {
            root = new ObjectMapper().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        AlmProjectRef project = new AlmProjectRef(root.get("project").get("domain").asString(),
                root.get("project").get("project").asString());
        Map<String, String> roots = new LinkedHashMap<>();
        root.get("rootIds").properties().forEach(e -> roots.put(e.getKey(), e.getValue().asString()));
        List<AlmEntityType> testTypes = testTypesOverride != null ? testTypesOverride : types(root.get("testTypes"));
        Map<Integer, AlmList> lists = new LinkedHashMap<>();
        for (JsonNode l : root.get("lists")) {
            List<AlmList.AlmListItem> items = new ArrayList<>();
            for (JsonNode i : l.get("items")) {
                items.add(new AlmList.AlmListItem(i.get("value").asString(), i.get("logicalName").asString()));
            }
            lists.put(l.get("id").asInt(), new AlmList(l.get("id").asInt(), l.get("name").asString(), items));
        }
        Map<String, TabDto.Link> shapes = new LinkedHashMap<>();
        root.get("linkShapes").properties().forEach(e -> {
            JsonNode s = e.getValue();
            Map<String, String> fixed = new LinkedHashMap<>();
            s.get("fixed").properties().forEach(f -> fixed.put(f.getKey(), f.getValue().asString()));
            shapes.put(e.getKey(), new TabDto.Link(s.get("collection").asString(),
                    s.get("ownerField").asString(), s.get("targetField").asString(), fixed));
        });
        List<String> unverified = new ArrayList<>();
        root.get("unverified").forEach(u -> unverified.add(u.asString()));
        return ProjectContext.of(project, roots, types(root.get("requirementTypes")), testTypes, lists,
                shapes, unverified);
    }

    private static List<AlmEntityType> types(JsonNode array) {
        List<AlmEntityType> out = new ArrayList<>();
        for (JsonNode t : array) {
            JsonNode cov = t.get("hasDirectCoverage");
            out.add(new AlmEntityType(t.get("id").asString(), t.get("name").asString(),
                    cov == null || cov.isNull() ? Optional.empty() : Optional.of(cov.asBoolean())));
        }
        return out;
    }

    /**
     * The real {@link AlmWriteValidator} over a catalog that serves the captured field metadata for
     * every entity the generator writes and the context's lists — so a preview is validated against what the
     * sandbox actually declares, not against a hand-written stub.
     */
    public static AlmWriteValidator validator(ProjectContext context) {
        AlmMetadataCatalog catalog = mock(AlmMetadataCatalog.class);
        Map<String, Path> files = Map.of(
                "requirement", FIXTURES.resolve("customization-fields-requirement.json"),
                "test", FIXTURES.resolve("customization-fields-test.json"),
                "test-folder", FIXTURES.resolve("customization-fields-test-folder.json"),
                "requirement-coverage", FIXTURES.resolve("write-probe/customization-fields-requirement-coverage.json"),
                "release-folder", FIXTURES.resolve("customization-fields-release-folder.json"),
                "release", FIXTURES.resolve("customization-fields-release.json"),
                "release-cycle", FIXTURES.resolve("customization-fields-release-cycle.json"),
                "milestone", FIXTURES.resolve("customization-fields-milestone.json"),
                "req-trace", FIXTURES.resolve("write-probe/customization-fields-req-trace.json"));
        files.forEach((entity, file) -> {
            List<FieldDescriptor> fields = parse(file);
            when(catalog.fields(any(), eq(entity))).thenReturn(fields);
            when(catalog.fields(any(), eq(entity), anyString())).thenReturn(fields);
        });
        when(catalog.list(any(), anyInt())).thenAnswer(inv ->
                Optional.ofNullable(context.lists().get(inv.<Integer>getArgument(1))));
        return new AlmWriteValidator(catalog);
    }

    private static List<FieldDescriptor> parse(Path file) {
        try {
            return AlmMetadataParser.parseFields(Files.readString(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Properties for a test that executes: the masked sandbox allowlisted, execution ON, manifests
     * under {@code manifestDir}. ⚠️ Tests only — application.properties keeps every default off.
     */
    public static GeneratorProperties executingProperties(Path manifestDir) {
        GeneratorProperties p = new GeneratorProperties();
        p.setAllowedProjects(List.of(GeneratorProperties.SANDBOX));
        p.setExecuteEnabled(true);
        p.setManifestDir(manifestDir);
        return p;
    }

    /** A gate over {@code props} where {@code sandbox} is the credentialed (and only enrolled) project. */
    public static GeneratorGate gate(GeneratorProperties props, AlmProjectRef sandbox) {
        return new GeneratorGate(props, new AlmAccessPolicy(sandbox, Set.of()));
    }

    /**
     * A permit for {@code run}, minted the only way there is: rendering its preview against the
     * fixture validator and asking the gate.
     */
    public static WritePermit permit(GeneratorGate gate, ResolvedRun run, ProjectContext context) {
        DryRunPreview preview = new PreviewRenderer().render(run, context, validator(context));
        return gate.permit(context.project(), run.digest(), preview);
    }

    /** A plan against the masked sandbox. */
    public static GenerationPlan plan(Long seed, int folders, int testsPerFolder, int requirements,
                                      double density, String subtype, LocalDate anchor) {
        return new GenerationPlan("DOM", "SANDBOX", seed,
                new GenerationPlan.Counts(folders, testsPerFolder, requirements),
                new GenerationPlan.Density(density),
                new GenerationPlan.Options(subtype, anchor));
    }
}
