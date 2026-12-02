package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmEntityClient;
import ai.surgeone.altalm.bff.alm.read.AlmEntityPage;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

/**
 * A record's version history in a version-controlled project (P6, #174) - READ ONLY.
 *
 * <p>⚠️ Check-out, check-in and undo are deliberately absent. The only version-controlled projects reachable are
 * other teams' live projects, and probes write to the sandbox alone - which is not version-controlled (ALM refuses
 * every {@code /versions} call there). An untested write sequence on someone else's records is not a feature.
 */
@Service
public class VersionService {

    /** One version, as the tab shows it. Strings as ALM sends them; an absent field is "". */
    public record Version(String number, String date, String time, String user, String comments, String status) {
    }

    private final AlmEntityClient entities;
    private final AlmAccessPolicy policy;

    public VersionService(AlmEntityClient entities, AlmAccessPolicy policy) {
        this.entities = entities;
        this.policy = policy;
    }

    /** Newest version first. */
    public List<Version> versions(AlmProjectRef project, String collection, String id) {
        policy.checkRead(project);
        if (id == null || !id.matches("\\d+")) {
            throw new IllegalArgumentException("a record id is required, got '" + id + "'");
        }
        if (!AlmCollections.isModule(collection)) {
            throw new IllegalArgumentException("versions are only kept for a record, not for '" + collection + "'");
        }
        return entities.versions(project, collection, id).entities().stream()
                .map(VersionService::toVersion)
                .sorted(Comparator.comparingLong((Version v) -> number(v.number())).reversed())
                .toList();
    }

    private static Version toVersion(AlmEntityPage.AlmEntity e) {
        return new Version(e.first("vc-version-number").orElse(""), e.first("vc-checkin-date").orElse(""),
                e.first("vc-checkin-time").orElse(""), e.first("vc-checkin-user-name").orElse(""),
                e.first("vc-checkin-comments").orElse(""), e.first("vc-status").orElse(""));
    }

    private static long number(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
