package ai.surgeone.altalm.bff.generator.plan;

import java.util.Objects;

/**
 * One value of one field of a planned row — before any id exists.
 *
 * <p>A plan is resolved before anything is written, so a child cannot hold its parent's id: there
 * is none yet. It holds a {@link Ref} to the parent's node key instead, and the executor substitutes
 * the id once the parent is settled. Tree roots are symbolic for the same reason they are discovered
 * rather than hardcoded (ADR 0005): the root of {@code test-folders} is id 2 on the sandbox and need
 * not be anywhere else (probe 15).
 */
public sealed interface FieldValue permits FieldValue.Literal, FieldValue.Ref, FieldValue.Root {

    /** A value sent exactly as written. */
    record Literal(String value) implements FieldValue {
        public Literal {
            Objects.requireNonNull(value, "value");
        }
    }

    /** The id the node with this key will have once it is created. */
    record Ref(String nodeKey) implements FieldValue {
        public Ref {
            Objects.requireNonNull(nodeKey, "nodeKey");
        }
    }

    /**
     * The id of {@code collection}'s tree root, from the loaded {@code ProjectContext}. ⚠️ Never the
     * {@code -1} sentinel above a root: that is not a row and a child posted against it 500s
     * (probe 27).
     */
    record Root(String collection) implements FieldValue {
        public Root {
            Objects.requireNonNull(collection, "collection");
        }
    }

    static Literal literal(String value) {
        return new Literal(value);
    }

    static Ref ref(String nodeKey) {
        return new Ref(nodeKey);
    }

    static Root root(String collection) {
        return new Root(collection);
    }
}
