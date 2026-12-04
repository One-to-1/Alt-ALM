package ai.surgeone.altalm.bff.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.surgeone.altalm.bff.alm.metadata.AlmEntityType;
import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmList;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Schema drift's snapshot (P7b #4): fields with their list by NAME, subtypes, lists - and gaps reported as gaps. */
class SchemaServiceTest {

    private static final AlmProjectRef P = new AlmProjectRef("DOM", "PROJ");

    private final AlmMetadataCatalog metadata = mock(AlmMetadataCatalog.class);
    private final SchemaService service = new SchemaService(metadata);

    private static FieldDescriptor field(String name, AlmFieldType type, int listId) {
        return new FieldDescriptor(name, "X_" + name, type, "Label " + name, true, true, false, false, false, true,
                true, true, listId, 40);
    }

    @Test
    @DisplayName("a field names its lookup list, not the per-project list id; a user-NN field is marked a UDF")
    void listByName() {
        when(metadata.listsStrict(P)).thenReturn(Map.of(7, new AlmList(7, "Severity",
                List.of(new AlmList.AlmListItem("1-Low", "low"), new AlmList.AlmListItem("2-High", "high")))));
        when(metadata.fields(eq(P), anyString())).thenReturn(List.of());
        when(metadata.typesStrict(eq(P), anyString())).thenReturn(List.of());
        when(metadata.fields(P, "defect")).thenReturn(List.of(field("severity", AlmFieldType.LOOKUP_LIST, 7),
                field("user-01", AlmFieldType.STRING, 0), field("odd", AlmFieldType.LOOKUP_LIST, 99)));

        SchemaService.Schema schema = service.snapshot(P, false);

        SchemaService.Entity defect = schema.entities().stream().filter(e -> e.entity().equals("defect"))
                .findFirst().orElseThrow();
        assertThat(defect.fields()).extracting(SchemaService.Field::list).containsExactly("Severity", null, "#99");
        assertThat(defect.fields()).extracting(SchemaService.Field::udf).containsExactly(false, true, false);
        assertThat(schema.lists()).singleElement().satisfies(l -> {
            assertThat(l.name()).isEqualTo("Severity");
            assertThat(l.values()).containsExactly("1-Low", "2-High");
        });
        assertThat(schema.entities()).extracting(SchemaService.Entity::entity)
                .containsExactlyElementsOf(SchemaService.ENTITIES);
    }

    @Test
    @DisplayName("an unreadable part is null with its reason, never an empty list that would read as 'none'")
    void gapsAreReported() {
        when(metadata.listsStrict(P)).thenThrow(new IllegalStateException("lists 500"));
        when(metadata.fields(eq(P), anyString())).thenReturn(List.of());
        when(metadata.typesStrict(eq(P), anyString()))
                .thenReturn(List.of(new AlmEntityType("1", "Folder", Optional.empty(), "")));
        when(metadata.typesStrict(P, "defect")).thenThrow(new IllegalStateException("types 500"));

        SchemaService.Schema schema = service.snapshot(P, false);

        assertThat(schema.listsError()).isEqualTo("lists 500");
        SchemaService.Entity defect = schema.entities().stream().filter(e -> e.entity().equals("defect"))
                .findFirst().orElseThrow();
        assertThat(defect.subtypes()).isNull();
        assertThat(defect.errors()).containsEntry("subtypes", "types 500");
        SchemaService.Entity requirement = schema.entities().get(0);
        assertThat(requirement.subtypes()).containsExactly("Folder");
    }

    @Test
    @DisplayName("fresh=true drops the project's cached metadata first (the cache has no expiry, ADR 0005)")
    void freshInvalidates() {
        when(metadata.listsStrict(P)).thenReturn(Map.of());
        when(metadata.fields(eq(P), anyString())).thenReturn(List.of());
        when(metadata.typesStrict(eq(P), anyString())).thenReturn(List.of());

        service.snapshot(P, true);

        verify(metadata).invalidate(P);
    }
}
