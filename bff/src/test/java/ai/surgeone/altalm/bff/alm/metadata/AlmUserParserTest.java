package ai.surgeone.altalm.bff.alm.metadata;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** {@code customization/users}, from the masked probe-44 fixture. */
class AlmUserParserTest {

    @Test
    @DisplayName("the masked fixture parses to one active user, and toString never renders a name")
    void fixture() throws IOException {
        List<AlmUser> users = AlmUserParser.parse(
                Files.readString(Path.of("..", "tests", "fixtures", "customization-users.json")));
        assertThat(users).hasSize(1);
        assertThat(users.getFirst().name()).isEqualTo("MASKED");
        assertThat(users.getFirst().active()).isTrue();
        assertThat(users.getFirst().toString()).doesNotContain("MASKED");
    }

    @Test
    @DisplayName("a user with no Name is skipped; UserActive false or N is inactive; absent is active")
    void edges() {
        List<AlmUser> users = AlmUserParser.parse("""
                {"users":[{"Name":""},{"Name":"a","UserActive":false},{"Name":"b","UserActive":"N"},
                          {"Name":"c"}]}""");
        assertThat(users).extracting(AlmUser::name).containsExactly("a", "b", "c");
        assertThat(users).extracting(AlmUser::active).containsExactly(false, false, true);
        assertThat(AlmUserParser.parse("{}")).isEmpty();
        assertThat(AlmUserParser.parse("")).isEmpty();
    }
}
