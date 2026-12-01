package dev.agentsmaster.persistence;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.AttachmentUploadRepository.Upload;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The message-wide attachment totals (production issue 3, T3): the numbers the policy endpoint advertises
 * are the numbers the admission transaction enforces.
 */
class AttachmentBudgetTest {

    private static Upload file(String kind, long sizeBytes) {
        return new Upload(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(), "n" + sizeBytes,
            "application/octet-stream", kind, sizeBytes, "a".repeat(64), "/tmp/n", "READY", "k", null,
            Instant.EPOCH, Instant.EPOCH.plusSeconds(3600));
    }

    private static List<Upload> files(String kind, long each, int count) {
        var files = new ArrayList<Upload>(count);
        for (int index = 0; index < count; index++) files.add(file(kind, each));
        return files;
    }

    @Test
    void anEmptyOrAbsentMessageIsAlwaysLegal() {
        assertDoesNotThrow(() -> AttachmentBudget.check(null));
        assertDoesNotThrow(() -> AttachmentBudget.check(List.of()));
    }

    @Test
    void oneFileAtTheLimitIsLegal() {
        assertDoesNotThrow(() -> AttachmentBudget.check(List.of(file("file", 10_485_760L))));
    }

    @Test
    void eightFullFilesExceedTheMessageTotalEvenThoughEachIsLegal() {
        var refused = assertThrows(RepositoryException.class,
            () -> AttachmentBudget.check(files("file", 10_485_760L, 8)));
        assertEquals(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED, refused.code());
    }

    @Test
    void exactlyTheMessageTotalIsLegalAndOneByteMoreIsNot() {
        assertDoesNotThrow(() -> AttachmentBudget.check(files("archive", 8_388_608L, 4)));
        var over = new ArrayList<>(files("archive", 8_388_608L, 4));
        over.add(file("file", 1));
        var refused = assertThrows(RepositoryException.class, () -> AttachmentBudget.check(over));
        assertEquals(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED, refused.code());
    }

    @Test
    void imagesAreBoundedSeparatelyFromTheFileTotal() {
        // Four images of 1.5 MiB are 6 MiB: well inside the message total, over the native-image total.
        var refused = assertThrows(RepositoryException.class,
            () -> AttachmentBudget.check(files("image", 1_572_864L, 4)));
        assertEquals(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED, refused.code());
        assertDoesNotThrow(() -> AttachmentBudget.check(files("image", 1_048_576L, 4)));
    }

    @Test
    void aLargeArchiveDoesNotCountAsAnImage() {
        assertDoesNotThrow(() -> AttachmentBudget.check(List.of(file("archive", 9_000_000L),
            file("file", 1_000_000L))));
    }
}
