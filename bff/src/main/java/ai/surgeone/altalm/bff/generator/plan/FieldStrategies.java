package ai.surgeone.altalm.bff.generator.plan;

import ai.surgeone.altalm.bff.alm.metadata.AlmList;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Values for typed fields, drawn only from what the project itself declares.
 *
 * <p>The rule for every method: <strong>omit, never invent</strong>. A lookup field whose list is
 * missing or empty gets no value at all rather than a plausible string ALM might refuse — or worse,
 * accept into a list it does not belong to.
 */
public final class FieldStrategies {

    private FieldStrategies() {
    }

    /**
     * A value from the field's own list, or empty when there is nothing to choose from: listId 0
     * (unbound), a list this project does not define, or a list with no items.
     */
    public static Optional<String> lookup(int listId, Map<Integer, AlmList> lists, SplitMix64 r) {
        if (listId <= 0) {
            return Optional.empty();
        }
        AlmList list = lists.get(listId);
        if (list == null || list.values().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(r.pick(list.values()));
    }

    /**
     * One of the project's users, by login.
     *
     * @param sortedUsers logins in a deterministic order — the caller's job, since ALM's own order is
     *                    not a promise and the same seed must pick the same user on every day
     * @throws IllegalArgumentException when there are none; a UsersList value cannot be omitted
     *                                  when the field is required, and must never be made up
     */
    public static String user(List<String> sortedUsers, SplitMix64 r) {
        if (sortedUsers.isEmpty()) {
            throw new IllegalArgumentException("no users to choose from");
        }
        return r.pick(sortedUsers);
    }

    /** A date between {@code backDays} days before the anchor and the anchor itself, inclusive. */
    public static LocalDate date(LocalDate anchor, SplitMix64 r, int backDays) {
        if (backDays < 0) {
            throw new IllegalArgumentException("backDays must not be negative");
        }
        return anchor.minusDays(r.nextInt(backDays + 1));
    }
}
