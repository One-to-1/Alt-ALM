package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmList;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.stereotype.Service;

/**
 * My Homepage's schema drift check (P7b #4): one project's customization as a comparable snapshot - every field of the
 * main entities with the properties a migration or an integration mapping depends on, each entity's subtypes, and
 * every lookup list with its values. READ-ONLY: metadata, no record data.
 *
 * <p>Lists are keyed by NAME, not id: a list id is a per-project database key, so two projects holding the same list
 * normally number it differently. A field therefore carries its list's name ({@code list}), resolved here.
 */
@Service
public class SchemaService {

    /** The entities a migration moves, in ALM's module order. */
    public static final List<String> ENTITIES = List.of("requirement", "test", "design-step", "test-set",
            "test-instance", "run", "defect", "release", "release-cycle", "test-folder", "test-set-folder");

    /**
     * One field. {@code list} is the bound lookup list's name, or null; {@code udf} marks a user-defined field
     * ({@code user-NN}), whose label is the only clue to what it holds and so is the thing to compare.
     */
    public record Field(String name, String label, String type, boolean required, boolean editable, boolean system,
                        boolean virtual, boolean multiValue, int size, String list, String references, boolean udf) {
    }

    /** One entity. A part that could not be read is null with its reason in {@code errors}, never an empty list. */
    public record Entity(String entity, List<Field> fields, List<String> subtypes, Map<String, String> errors) {
    }

    public record LookupList(String name, List<String> values) {
    }

    public record Schema(String project, String readAt, List<Entity> entities, List<LookupList> lists,
                         String listsError) {
    }

    private final AlmMetadataCatalog metadata;

    public SchemaService(AlmMetadataCatalog metadata) {
        this.metadata = metadata;
    }

    /**
     * @param fresh drop this project's cached metadata first. The cache has no expiry on purpose (ADR 0005); a drift
     *              check made right after someone changed the customization must be able to ask for the live answer.
     */
    public Schema snapshot(AlmProjectRef project, boolean fresh) {
        if (fresh) {
            metadata.invalidate(project);
        }
        String readAt = OffsetDateTime.now(ZoneOffset.UTC).withNano(0).toString();
        Map<Integer, AlmList> lists = null;
        String listsError = null;
        try {
            lists = metadata.listsStrict(project);
        } catch (AlmAccessPolicy.AccessDeniedException denied) {
            throw denied;
        } catch (RuntimeException e) {
            listsError = message(e);
        }
        Map<Integer, AlmList> byId = lists == null ? Map.of() : lists;

        List<Entity> entities = new ArrayList<>();
        Map<String, Future<Entity>> pending = new LinkedHashMap<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String entity : ENTITIES) {
                pending.put(entity, pool.submit(() -> entityOf(project, entity, byId)));
            }
            for (Map.Entry<String, Future<Entity>> e : pending.entrySet()) {
                try {
                    entities.add(e.getValue().get());
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    if (cause instanceof AlmAccessPolicy.AccessDeniedException denied) {
                        throw denied;
                    }
                    entities.add(new Entity(e.getKey(), null, null, Map.of("entity", message(cause))));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    entities.add(new Entity(e.getKey(), null, null, Map.of("entity", "interrupted")));
                }
            }
        }
        List<LookupList> out = byId.values().stream()
                .map(l -> new LookupList(l.name(), l.items().stream().map(AlmList.AlmListItem::value).toList()))
                .sorted(Comparator.comparing(LookupList::name, Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();
        return new Schema(project.domain() + "/" + project.project(), readAt, entities, out, listsError);
    }

    private Entity entityOf(AlmProjectRef project, String entity, Map<Integer, AlmList> lists) {
        Map<String, String> errors = new LinkedHashMap<>();
        List<Field> fields = null;
        try {
            fields = metadata.fields(project, entity).stream().map(f -> field(f, lists)).toList();
        } catch (AlmAccessPolicy.AccessDeniedException denied) {
            throw denied;
        } catch (RuntimeException e) {
            errors.put("fields", message(e));
        }
        List<String> subtypes = null;
        try {
            subtypes = metadata.typesStrict(project, entity).stream().map(AlmEntityType::name).toList();
        } catch (AlmAccessPolicy.AccessDeniedException denied) {
            throw denied;
        } catch (RuntimeException e) {
            // defect's types endpoint answers 500 on the sandbox: a gap, reported, not "no subtypes".
            errors.put("subtypes", message(e));
        }
        return new Entity(entity, fields, subtypes, errors);
    }

    private static Field field(FieldDescriptor f, Map<Integer, AlmList> lists) {
        AlmList list = f.listId() > 0 ? lists.get(f.listId()) : null;
        String listName = list != null ? list.name() : (f.listId() > 0 ? "#" + f.listId() : null);
        String refs = f.referencedEntity() == null || f.referencedEntity().isBlank() ? null : f.referencedEntity();
        return new Field(f.name(), f.label(), f.type() == null ? null : f.type().name(), f.required(), f.editable(),
                f.system(), f.virtual(), f.supportsMultivalue(), f.size(), listName, refs,
                f.name() != null && f.name().startsWith("user-"));
    }

    private static String message(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
