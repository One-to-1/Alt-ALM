package ai.surgeone.altalm.bff.alm.write;

import ai.surgeone.altalm.bff.alm.metadata.AlmFieldType;
import ai.surgeone.altalm.bff.alm.metadata.AlmMetadataCatalog;
import ai.surgeone.altalm.bff.alm.metadata.FieldDescriptor;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;

import java.util.Optional;

/**
 * {@link AlmFieldResolver} backed by the runtime metadata catalog.
 *
 * <p>Resolves against <strong>the project the write went to</strong>. It used to be bound to the
 * sandbox, back when writes could go nowhere else; since the 2026-08-18 lift every enrolled project
 * is writable, and field ids and physical names are per-project (ADR 0005), so a sandbox-bound
 * resolver would answer a write to another project with a plausible logical name for the wrong
 * column. Corrected 2026-11-30 (P4a build plan, S1).
 */
public final class AlmMetadataFieldResolver implements AlmFieldResolver {

    private final AlmMetadataCatalog catalog;

    public AlmMetadataFieldResolver(AlmMetadataCatalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public Optional<Resolved> byPhysicalName(AlmProjectRef project, String entity, String physicalName) {
        if (project == null || entity == null || entity.isBlank() || physicalName == null || physicalName.isBlank()) {
            return Optional.empty();
        }
        try {
            return catalog.fields(project, entity).stream()
                    .filter(f -> physicalName.equalsIgnoreCase(f.physicalName()))
                    .findFirst()
                    .map(f -> new Resolved(f.name(), defaultValueFor(f)));
        } catch (RuntimeException e) {
            // This runs inside a failed write's recovery. An unreachable or unparseable metadata
            // response here must not replace the server's original error - which is the useful one -
            // with a metadata error about the attempt to explain it.
            return Optional.empty();
        }
    }

    /**
     * A value that satisfies the column without asserting anything about the record.
     *
     * <p>The field being resolved is one metadata says is <em>not required and not editable</em>
     * while the server demands it (probe 9), so there is no user intent to consult — something has
     * to choose, and the only defensible choice is the type's zero value.
     *
     * <p>⚠️ Type-driven rather than a blanket empty string: {@code ""} in a Number column is a
     * second 500 that looks exactly like the first one, which would make the retry appear not to
     * work rather than appear to be sending the wrong value.
     */
    private static String defaultValueFor(FieldDescriptor field) {
        AlmFieldType type = field.type();
        if (type == AlmFieldType.NUMBER) {
            return "0";
        }
        // Dates, lists, references and users all take an empty value more gracefully than a
        // fabricated one: a made-up id would point at a real row somewhere.
        return "";
    }
}
