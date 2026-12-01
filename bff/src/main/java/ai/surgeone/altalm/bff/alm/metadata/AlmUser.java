package ai.surgeone.altalm.bff.alm.metadata;

import java.util.Objects;

/**
 * One project user, from {@code customization/users} (probe 42(d), probe 44).
 *
 * <p>Only what a write needs: {@code name} is the login, the value a {@code UsersList} field such as
 * a defect's {@code detected-by} stores. ⚠️ Both are personal data of a real person: {@link #toString}
 * never renders them, so a user cannot reach a log line by accident.
 *
 * @param name     the login — the value a UsersList field holds
 * @param fullName the display name, possibly empty
 * @param active   whether ALM marks the user active ({@code UserActive})
 */
public record AlmUser(String name, String fullName, boolean active) {

    public AlmUser {
        Objects.requireNonNull(name, "name");
        fullName = fullName == null ? "" : fullName;
    }

    @Override
    public String toString() {
        return "AlmUser[masked]";
    }
}
