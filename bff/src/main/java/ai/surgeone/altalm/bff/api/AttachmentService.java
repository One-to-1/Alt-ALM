package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmAttachmentClient;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient;
import ai.surgeone.altalm.bff.alm.write.AlmWriteOutcome;
import ai.surgeone.altalm.bff.alm.write.AlmWriteResult;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Attaching files to records, and removing them — the write half of the Attachments tab.
 *
 * <p>Every request reaches ALM through {@link AlmWriteClient}, as {@code ApiIsReadOnlyTest}
 * requires. This class adds the two things that client cannot know: what to call the file, and how
 * to tell whether an upload that answered 5xx landed.
 *
 * <h2>Probe 40, which shapes all of it</h2>
 *
 * <ul>
 *   <li>A duplicate name is <strong>renamed, not refused</strong>: a second {@code a.txt} is stored
 *       as {@code a1.txt} and answers 201. So the name sent is not an identifier, and the name
 *       stored is reported back rather than assumed.
 *   <li>Verifying an {@code UNKNOWN} upload therefore cannot ask "is there a file with my name?" —
 *       one may have been there before, and mine may have been renamed. It asks instead whether
 *       <strong>exactly one attachment appeared</strong> that was not listed before the upload,
 *       <strong>with the size that was sent</strong>. That costs one list read before every upload,
 *       which is the price of having a question that can be answered afterwards.
 * </ul>
 */
@Service
public class AttachmentService {

    private final AlmWriteClient writes;
    private final AlmAttachmentClient reads;
    private final AlmAccessPolicy policy;

    public AttachmentService(AlmWriteClient writes, AlmAttachmentClient reads,
                             AlmAccessPolicy policy) {
        this.writes = writes;
        this.reads = reads;
        this.policy = policy;
    }

    /**
     * Attaches one file.
     *
     * @param requestedName the name the browser reported. Reduced to its last path segment and
     *                      cleaned of characters that could break a multipart header — see
     *                      {@link #cleanName}. The response says when either changed it
     */
    public WriteDto.WriteResponse upload(AlmProjectRef project, String collection, String id,
                                         String requestedName, byte[] content) {
        return upload(project, collection, id, requestedName, content, false);
    }

    private WriteDto.WriteResponse upload(AlmProjectRef project, String collection, String id,
                                          String requestedName, byte[] content, boolean richContent) {
        policy.checkWrite(project);
        requireModule(collection);
        String name = cleanName(requestedName);

        Set<String> before = idsOf(reads.list(project, collection, id));
        AlmWriteClient.UploadResult upload = writes.upload(project, collection, id, name, content, richContent);
        AlmWriteResult result = upload.result();

        if (result.needsVerification()) {
            result = writes.verify(result, () -> appearedSince(project, collection, id, before,
                    content.length));
        }
        return WriteDto.WriteResponse.of(result,
                detailFor(result, requestedName, name, upload.storedName()));
    }

    /**
     * Files an image a memo will embed (P5): an ordinary upload, verified the same way, but as rich content
     * ({@code ref-subtype=1}) and only for a file whose bytes really are PNG, JPEG or GIF - the formats the
     * read path's image route will serve inline. Anything else would be filed and then never display.
     */
    public WriteDto.WriteResponse uploadMemoImage(AlmProjectRef project, String collection, String id,
                                                  String requestedName, byte[] content) {
        if (!(AttachmentController.looksLike("image/png", content)
                || AttachmentController.looksLike("image/jpeg", content)
                || AttachmentController.looksLike("image/gif", content))) {
            throw new IllegalArgumentException("only a PNG, JPEG or GIF image can be embedded in a memo");
        }
        return upload(project, collection, id, requestedName, content, true);
    }

    /** Removes one attachment, by id. A removed attachment is one that is no longer listed. */
    public WriteDto.WriteResponse delete(AlmProjectRef project, String collection, String id,
                                         String attachmentId) {
        policy.checkWrite(project);
        requireModule(collection);
        AlmWriteResult result = writes.deleteAttachment(project, collection, id, attachmentId);
        if (result.needsVerification()) {
            result = writes.verify(result, () -> idsOf(reads.list(project, collection, id))
                    .contains(attachmentId) ? Optional.empty() : Optional.of(attachmentId));
        }
        return WriteDto.WriteResponse.of(result, switch (result.outcome()) {
            case COMMITTED -> "removed";
            case REJECTED -> result.errorTitle().isBlank()
                    ? "ALM refused to remove the attachment" : result.errorTitle();
            case UNKNOWN -> result.verifiedId().isPresent()
                    ? "ALM returned a server error, but the attachment is no longer listed — it "
                            + "appears to have been removed"
                    : "ALM returned a server error and the attachment may or may not have been "
                            + "removed. Refresh the list before trying again";
        });
    }

    // ==========================================================================================

    /**
     * The name to send: the last path segment, with header-breaking characters replaced by
     * {@code _}.
     *
     * <p>Replaced, not refused: a file called {@code he said "hi".txt} is a legitimate file on
     * Linux and macOS, and refusing it would leave the user renaming files on disk to work around a
     * header encoding. The response reports the change, so nothing is renamed silently.
     *
     * <p>⚠️ Path separators go too, though ALM was not probed with them: a name is not a path, and
     * finding out what ALM's file store does with {@code ..\} is not an experiment to run on a
     * shared tenant. Everything else — non-ASCII, {@code ; , # % & ( ) [ ] '} — round-tripped
     * exactly in probe 40 and is left alone.
     */
    static String cleanName(String requested) {
        if (requested == null || requested.isBlank()) {
            throw new IllegalArgumentException("a file name is required");
        }
        String base = requested;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        String cleaned = base.replaceAll("[\\p{Cntrl}\"\\\\/]", "_").strip();
        if (cleaned.isEmpty() || cleaned.chars().allMatch(c -> c == '.' || c == '_')) {
            throw new IllegalArgumentException("the file name has nothing usable left in it");
        }
        return cleaned;
    }

    /** Collections that show an Attachments tab — the browsable modules, and nothing else. */
    private static void requireModule(String collection) {
        if (!AlmCollections.isModule(collection)) {
            throw new IllegalArgumentException("unknown collection '" + collection + "'");
        }
    }

    /**
     * The one attachment that is new since {@code before} and has the size sent, or empty.
     *
     * <p>Zero or several is empty on purpose, as everywhere else verification runs: several new
     * files of the same size means someone else uploaded concurrently, and picking one would attach
     * their file's id to this write.
     */
    private Optional<String> appearedSince(AlmProjectRef project, String collection, String id,
                                           Set<String> before, long size) {
        List<AlmAttachmentClient.AlmAttachment> fresh = reads.list(project, collection, id).stream()
                .filter(a -> !before.contains(a.id()))
                .filter(a -> a.size() == size)
                .toList();
        return fresh.size() == 1 ? Optional.of(fresh.getFirst().id()) : Optional.empty();
    }

    private static Set<String> idsOf(List<AlmAttachmentClient.AlmAttachment> attachments) {
        return attachments.stream()
                .map(AlmAttachmentClient.AlmAttachment::id)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * What to tell the user, which for a committed upload is mostly about the NAME.
     *
     * <p>Two different renames can happen and they are reported differently: ours (a character a
     * header cannot carry), and ALM's (a file with that name is already attached, probe 40).
     */
    static String detailFor(AlmWriteResult result, String requested, String sent,
                            Optional<String> stored) {
        if (result.outcome() == AlmWriteOutcome.COMMITTED) {
            String storedName = stored.orElse(sent);
            if (!storedName.equals(sent)) {
                return "attached as '" + storedName + "' — a file named '" + sent
                        + "' is already attached to this record, so ALM renamed it";
            }
            if (!sent.equals(requested)) {
                return "attached as '" + sent + "' — characters a file name cannot carry here "
                        + "were replaced";
            }
            return "attached";
        }
        if (result.outcome() == AlmWriteOutcome.REJECTED) {
            return result.errorTitle().isBlank()
                    ? "ALM refused the file" : result.errorTitle();
        }
        return result.verifiedId().isPresent()
                ? "ALM returned a server error, but the file is now listed — it appears to have "
                        + "been attached. Do not upload it again"
                : "ALM returned a server error and the outcome is genuinely unknown: the file may "
                        + "still have been attached. Refresh the list before uploading it again — "
                        + "a second upload is stored under a new name, not merged";
    }
}
