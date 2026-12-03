package ai.surgeone.altalm.bff.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** P6 #117/#160: ALM favorites as grid views. The shape is an enrolled project's (2026-12-02); values invented. */
class FavoritesServiceTest {

    private static final String JSON = """
            {"Favorites":[
              {"id":7,"name":"Open high","is-public":true,
               "Filter":{"Where":{"Field":[{"Name":"status","Value":"Open"},{"Name":"priority","Value":"1-High OR 2-Medium"},{"Name":"father-name","Value":"^Requirements\\\\A B^"}]},
                         "Sort":{"Field":[{"Name":"name","Direction":"ASC","Order":2},{"Name":"id","Direction":"DESC","Order":1}]},
                         "Grouping":{"Field":[]},"KeepHierarchical":false,"KeepDescendants":false,"Entity":"defect"},
               "Layout":{"ViewLogicalName":"x","columns":[{"Name":"id","Width":60,"Entity":"defect"},{"Name":"name","Width":200,"Entity":"defect"}]}},
              {"id":8,"name":"mine","is-public":false,"Filter":{"Entity":"defect"},"Layout":{"columns":[]}},
              {"id":9,"name":"Reqs","is-public":true,"Filter":{"Entity":"requirement"},"Layout":{"columns":[]}}
            ]}""";

    @Test
    @DisplayName("public favorites of the grid's entity, with filters, the first sort key and the columns")
    void parses() {
        List<FavoritesService.Favorite> f = FavoritesService.parse(JSON, "defect");
        assertThat(f).hasSize(1);
        FavoritesService.Favorite open = f.getFirst();
        assertThat(open.name()).isEqualTo("Open high");
        // An OR expression is not a literal the grid can send; a caret-quoted path is (probe 56).
        assertThat(open.filters()).isEqualTo(Map.of("status", "Open", "father-name", "^Requirements\\A B^"));
        assertThat(open.unsentFilters()).containsExactly("priority");
        assertThat(open.sort()).isEqualTo("id");
        assertThat(open.desc()).isTrue();
        assertThat(open.columns()).containsExactly("id", "name");
    }

    @Test
    @DisplayName("only a bare token or ONE wrapped literal is sendable - never an expression")
    void sendable() {
        assertThat(FavoritesService.sendable("5-High")).isTrue();
        assertThat(FavoritesService.sendable("\"2-Medium x\"")).isTrue();
        assertThat(FavoritesService.sendable("^Root\\Folder A^")).isTrue();
        assertThat(FavoritesService.sendable("5-High Or \"2-Medium x\"")).isFalse();
        assertThat(FavoritesService.sendable("\"a\" Or \"b\"")).isFalse();
        assertThat(FavoritesService.sendable("Not Completed")).isFalse();
        assertThat(FavoritesService.sendable("")).isFalse();
    }

    @Test
    @DisplayName("a private favorite is never offered, and an empty answer is an empty list")
    void privateAndEmpty() {
        assertThat(FavoritesService.parse(JSON, "defect")).extracting(FavoritesService.Favorite::name).doesNotContain("mine");
        assertThat(FavoritesService.parse("{\"Favorites\":[]}", "defect")).isEmpty();
        assertThat(FavoritesService.parse("", "defect")).isEmpty();
    }
}
