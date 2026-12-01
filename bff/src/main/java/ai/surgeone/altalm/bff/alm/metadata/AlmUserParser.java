package ai.surgeone.altalm.bff.alm.metadata;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * Parses {@code customization/users}: {@code {"users":[{"Name", "FullName", "UserActive", …}]}}
 * (probe 42(d), probe 44; fixture {@code tests/fixtures/customization-users.json}, every string
 * masked).
 *
 * <p>No HTTP dependency, like its siblings. A user without a {@code Name} is skipped — it could not
 * be the value of a UsersList field — and an absent {@code UserActive} reads as active, since ALM
 * only stopped sending it if the shape changed, and refusing every user would make defects
 * unplannable for a reason that is ours.
 */
public final class AlmUserParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AlmUserParser() {
    }

    /** @return users in server order; empty when the payload lists none */
    public static List<AlmUser> parse(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        JsonNode users = MAPPER.readTree(json).path("users");
        List<AlmUser> out = new ArrayList<>();
        if (!users.isArray()) {
            return out;
        }
        for (JsonNode u : users) {
            String name = u.path("Name").asString("");
            if (name.isBlank()) {
                continue;
            }
            JsonNode active = u.path("UserActive");
            boolean isActive = active.isMissingNode() || active.isNull()
                    || (active.isBoolean() ? active.asBoolean() : !"N".equalsIgnoreCase(active.asString("")));
            out.add(new AlmUser(name, u.path("FullName").asString(""), isActive));
        }
        return out;
    }
}
