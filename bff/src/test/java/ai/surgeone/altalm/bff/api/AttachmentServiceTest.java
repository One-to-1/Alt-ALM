package ai.surgeone.altalm.bff.api;

import ai.surgeone.altalm.bff.alm.read.AlmAccessPolicy;
import ai.surgeone.altalm.bff.alm.read.AlmAttachmentClient;
import ai.surgeone.altalm.bff.alm.read.AlmAttachmentClient.AlmAttachment;
import ai.surgeone.altalm.bff.alm.read.AlmProjectRef;
import ai.surgeone.altalm.bff.alm.session.AlmCredentials;
import ai.surgeone.altalm.bff.alm.write.AlmWriteClient;
import ai.surgeone.altalm.bff.alm.write.AlmWriteResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * What the BFF adds on top of {@link AlmWriteClient#upload}: the name it sends, the name it reports,
 * and how it decides whether a 5xx upload landed.
 *
 * <p>The verification cases are the reason this class exists as a unit test. Probe 40 showed ALM
 * renames a duplicate rather than refusing it, so "is there a file with my name" is the wrong
 * question after a 5xx — it answers yes for a file that was there before, and no for mine stored
 * under a new name.
 */
class AttachmentServiceTest {

    private static final AlmCredentials CREDENTIALS = new AlmCredentials(
            "https://alm.example.invalid/qcbin", "key", "secret", "DOMAIN", "SANDBOX");
    private static final AlmProjectRef SANDBOX = new AlmProjectRef("DOMAIN", "SANDBOX");

    private AlmWriteClient writes;
    private AlmAttachmentClient reads;
    private AttachmentService service;

    @BeforeEach
    void setUp() {
        writes = mock(AlmWriteClient.class);
        reads = mock(AlmAttachmentClient.class);
        service = new AttachmentService(writes, reads, AlmAccessPolicy.sandboxOnly(CREDENTIALS));
        // verify() is real behaviour on a mock-free path: run the finder, attach what it found.
        when(writes.verify(any(), any())).thenAnswer(inv -> {
            AlmWriteResult r = inv.getArgument(0);
            Supplier<Optional<String>> finder = inv.getArgument(1);
            return r.needsVerification() ? finder.get().map(r::verifiedAs).orElse(r) : r;
        });
    }

    private static AlmAttachment att(String id, String name, long size) {
        return new AlmAttachment(id, name, "", size, "");
    }

    @Nested
    @DisplayName("the name sent")
    class Names {

        @Test
        @DisplayName("a path is reduced to its last segment, either separator")
        void lastSegment() {
            assertThat(AttachmentService.cleanName("C:\\Users\\me\\report.pdf")).isEqualTo("report.pdf");
            assertThat(AttachmentService.cleanName("/home/me/report.pdf")).isEqualTo("report.pdf");
        }

        @Test
        @DisplayName("header-breaking characters are replaced, everything probe 40 round-tripped kept")
        void cleaning() {
            assertThat(AttachmentService.cleanName("he said \"hi\".txt")).isEqualTo("he said _hi_.txt");
            assertThat(AttachmentService.cleanName("a\r\nb.txt")).isEqualTo("a__b.txt");
            String survivor = "r\u00e9sum\u00e9 a b #1 (x) & y's [z] 50%;c,d.txt";
            assertThat(AttachmentService.cleanName(survivor)).isEqualTo(survivor);
        }

        @Test
        @DisplayName("a name with nothing usable left is refused, not sent as '_'")
        void nothingLeft() {
            for (String name : new String[]{"", "  ", "..", "C:\\dir\\", "\"\""}) {
                assertThatThrownBy(() -> AttachmentService.cleanName(name))
                        .as(name).isInstanceOf(IllegalArgumentException.class);
            }
        }
    }

    @Nested
    @DisplayName("what the user is told")
    class Detail {

        @Test
        @DisplayName("ALM's rename of a duplicate is reported, naming both files")
        void almRenamed() {
            WriteDto.WriteResponse r = upload("a.txt",
                    new AlmWriteClient.UploadResult(AlmWriteResult.committed("11", false),
                            Optional.of("a1.txt")));
            assertThat(r.outcome()).isEqualTo("COMMITTED");
            assertThat(r.detail()).contains("'a1.txt'").contains("'a.txt'").contains("already attached");
        }

        @Test
        @DisplayName("our own character replacement is reported too")
        void weRenamed() {
            WriteDto.WriteResponse r = upload("he said \"hi\".txt",
                    new AlmWriteClient.UploadResult(AlmWriteResult.committed("12", false),
                            Optional.of("he said _hi_.txt")));
            assertThat(r.detail()).contains("'he said _hi_.txt'").contains("replaced");
        }

        @Test
        @DisplayName("an unremarkable upload just says so")
        void plain() {
            WriteDto.WriteResponse r = upload("a.txt",
                    new AlmWriteClient.UploadResult(AlmWriteResult.committed("13", false),
                            Optional.of("a.txt")));
            assertThat(r.detail()).isEqualTo("attached");
            assertThat(r.id()).isEqualTo("13");
        }

        private WriteDto.WriteResponse upload(String requested, AlmWriteClient.UploadResult result) {
            when(reads.list(SANDBOX, "requirements", "7")).thenReturn(List.of());
            when(writes.upload(eq(SANDBOX), eq("requirements"), eq("7"), any(), any(), eq(false)))
                    .thenReturn(result);
            return service.upload(SANDBOX, "requirements", "7", requested, new byte[]{1});
        }
    }

    @Nested
    @DisplayName("resolving a 5xx upload")
    class Verification {

        private static final byte[] CONTENT = new byte[]{1, 2, 3};

        private WriteDto.WriteResponse uploadThatFailsWith5xx() {
            when(writes.upload(eq(SANDBOX), eq("requirements"), eq("7"), eq("a.txt"), any(), eq(false)))
                    .thenReturn(new AlmWriteClient.UploadResult(
                            AlmWriteResult.unknown("qccore.general-error", "boom", false),
                            Optional.empty()));
            return service.upload(SANDBOX, "requirements", "7", "a.txt", CONTENT);
        }

        @Test
        @DisplayName("one new attachment with the sent size resolves it - even under a renamed name")
        void foundUnderNewName() {
            when(reads.list(SANDBOX, "requirements", "7"))
                    .thenReturn(List.of(att("9", "a.txt", 50)))
                    .thenReturn(List.of(att("9", "a.txt", 50), att("10", "a1.txt", 3)));

            WriteDto.WriteResponse r = uploadThatFailsWith5xx();

            assertThat(r.outcome()).isEqualTo("UNKNOWN");
            assertThat(r.verified()).isTrue();
            assertThat(r.id()).isEqualTo("10");
        }

        @Test
        @DisplayName("a same-named file that was ALREADY there does not count")
        void preexistingNameIsNotEvidence() {
            when(reads.list(SANDBOX, "requirements", "7"))
                    .thenReturn(List.of(att("9", "a.txt", 3)))
                    .thenReturn(List.of(att("9", "a.txt", 3)));

            WriteDto.WriteResponse r = uploadThatFailsWith5xx();

            assertThat(r.verified()).isFalse();
            assertThat(r.detail()).contains("genuinely unknown");
        }

        @Test
        @DisplayName("two new files of that size is ambiguous, so nothing is claimed")
        void ambiguous() {
            when(reads.list(SANDBOX, "requirements", "7"))
                    .thenReturn(List.of())
                    .thenReturn(List.of(att("10", "a.txt", 3), att("11", "b.txt", 3)));

            assertThat(uploadThatFailsWith5xx().verified()).isFalse();
        }

        @Test
        @DisplayName("a new file of a different size is someone else's")
        void wrongSize() {
            when(reads.list(SANDBOX, "requirements", "7"))
                    .thenReturn(List.of())
                    .thenReturn(List.of(att("10", "a.txt", 4)));

            assertThat(uploadThatFailsWith5xx().verified()).isFalse();
        }
    }

    @Test
    @DisplayName("P5: a memo image is filed as rich content, and only when its bytes are a PNG, JPEG or GIF")
    void memoImage() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};
        when(reads.list(SANDBOX, "requirements", "7")).thenReturn(List.of());
        when(writes.upload(eq(SANDBOX), eq("requirements"), eq("7"), eq("shot.png"), any(), eq(true)))
                .thenReturn(new AlmWriteClient.UploadResult(AlmWriteResult.committed("21", false), Optional.of("shot.png")));

        assertThat(service.uploadMemoImage(SANDBOX, "requirements", "7", "shot.png", png).id()).isEqualTo("21");

        assertThatThrownBy(() -> service.uploadMemoImage(SANDBOX, "requirements", "7", "page.png",
                "<html>".getBytes())).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("PNG, JPEG or GIF");
        org.mockito.Mockito.verify(writes, org.mockito.Mockito.never())
                .upload(any(), any(), any(), eq("page.png"), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    @DisplayName("a delete that 5xx'd and is no longer listed is resolved as removed")
    void deleteVerifiedByAbsence() {
        when(writes.deleteAttachment(SANDBOX, "requirements", "7", "9"))
                .thenReturn(AlmWriteResult.unknown("", "", false));
        when(reads.list(SANDBOX, "requirements", "7")).thenReturn(List.of(att("8", "x", 1)));

        WriteDto.WriteResponse r = service.delete(SANDBOX, "requirements", "7", "9");

        assertThat(r.verified()).isTrue();
        assertThat(r.detail()).contains("no longer listed");
    }

    @Test
    @DisplayName("a collection that is not a module is refused before anything is read or written")
    void unknownCollection() {
        assertThatThrownBy(() -> service.upload(SANDBOX, "site-users", "7", "a.txt", new byte[]{1}))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(reads);
    }
}
