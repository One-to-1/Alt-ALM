package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Which link shape a project's relation metadata offers between two collections — read-only.
 *
 * <p><strong>Why this is its own class.</strong> The selection used to live only on
 * {@link LinkService#shapeFor}, and {@code LinkService} can also <em>write</em> a link. The record
 * generator (P4a S2) needs the shape at plan time, long before it may write anything, and its
 * routing guard ({@code GeneratorIsGatedTest}) allows exactly one generator class — the future
 * {@code GeneratorWriter} — to hold a write-capable service. Wrapping {@code LinkService} would have
 * satisfied the guard's wording while still handing the planner an object one cast away from a
 * write. So the selection moved here, over {@link TabService} alone: there is no
 * {@code RecordService} anywhere behind this class, which makes "the planner cannot write" a
 * property of the object graph rather than of a convention.
 *
 * <p>{@link LinkService#shapeFor} delegates to an instance of this class, so the UI path and the
 * generator select a shape by literally the same code.
 */
@Component
public class LinkShapes {

    private final TabService tabs;

    public LinkShapes(TabService tabs) {
        this.tabs = tabs;
    }

    /**
     * The one link shape the strip for {@code ownerCollection} offers into {@code linkCollection}
     * towards {@code targetCollection}. See {@link LinkService#shapeFor} for the full contract —
     * in particular why ambiguity is refused rather than resolved by taking the first match
     * (requirement traceability offers two opposite-direction tables into {@code req-traces}).
     *
     * @throws IllegalArgumentException when zero or several tables match
     */
    public TabDto.Link shapeFor(AlmProjectRef project, String ownerCollection,
                                String linkCollection, String targetCollection,
                                String ownerFieldOrNull) {
        List<TabDto.Link> linkable = tabs.strip(project, ownerCollection).tabs().stream()
                .flatMap(t -> t.tables().stream())
                .filter(t -> t.link() != null)
                .filter(t -> t.link().collection().equals(linkCollection))
                .filter(t -> t.targetCollection().equals(targetCollection))
                .map(TabDto.Table::link)
                .toList();
        List<TabDto.Link> matches = ownerFieldOrNull == null
                ? linkable
                : linkable.stream().filter(l -> l.ownerField().equals(ownerFieldOrNull)).toList();
        if (matches.size() != 1) {
            throw new IllegalArgumentException("expected exactly one link shape, found "
                    + matches.size() + " (" + linkable.size()
                    + " into that link collection towards that target"
                    + (ownerFieldOrNull == null
                            ? ", no owner field given — name one to choose a direction)"
                            : ", narrowed by owner field)"));
        }
        return matches.getFirst();
    }
}
