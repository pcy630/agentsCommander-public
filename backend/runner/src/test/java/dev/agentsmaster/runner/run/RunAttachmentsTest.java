package dev.agentsmaster.runner.run;

import dev.agentsmaster.adapter_api.driver.TurnAttachment;
import dev.agentsmaster.persistence.AttachmentRepository.Attachment;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Proving a turn's files before anything is launched (design §5.5).
 *
 * <p>What this test can prove: a row is handed over as the file the user's upload produced, in the order it
 * was admitted, and every way a file can stop matching that upload — deleted, replaced by a directory,
 * truncated, re-digested, renamed outside the root — is a refusal with a stable token rather than a turn
 * that quietly omits it. What it cannot prove is that the storage layer wrote those rows or that the
 * configured root is the installation's real one; both belong to the upload path and the wiring.
 */
class RunAttachmentsTest {

    @TempDir Path root;

    @Test void noRowsIsATextOnlyTurn() {
        assertEquals(List.of(), RunAttachments.resolve(List.of(), root, "fixture"));
    }

    @Test void absentRowsIsATextOnlyTurn() {
        assertEquals(List.of(), RunAttachments.resolve(null, root, "fixture"),
            "a run without attachment rows has nothing to prove and nothing to refuse");
    }

    @Test void anImageAndAFileKeepTheOrderAndKindOfTheRows() throws IOException {
        Path image = write("shot.png", "png-bytes");
        Path notes = write("notes.md", "notes");
        var rows = List.of(
            row(image, "shot.png", "image/png", "image", Files.size(image), sha256(image)),
            row(notes, "notes.md", "text/markdown", "file", Files.size(notes), sha256(notes)));

        var resolved = RunAttachments.resolve(rows, root, "fixture");

        assertEquals(2, resolved.size());
        assertEquals(TurnAttachment.Kind.IMAGE, resolved.get(0).kind());
        assertEquals(TurnAttachment.Kind.FILE, resolved.get(1).kind());
        assertEquals("shot.png", resolved.get(0).fileName());
        assertEquals("text/markdown", resolved.get(1).mime());
        assertEquals(image.toAbsolutePath().normalize().toString(), resolved.get(0).controlledPath());
        assertTrue(Path.of(resolved.get(0).controlledPath()).isAbsolute(),
            "a driver is handed an absolute controlled path, never a key relative to some working directory");
        assertEquals(rows.get(0).sha256(), resolved.get(0).sha256());
        assertEquals(rows.get(1).sizeBytes(), resolved.get(1).sizeBytes());
    }

    @Test void aLegacyRowWithoutADigestIsAccepted() throws IOException {
        Path file = write("old.txt", "legacy");
        var rows = List.of(row(file, "old.txt", "text/plain", "file", Files.size(file), null));

        var resolved = RunAttachments.resolve(rows, root, "fixture");

        assertEquals(1, resolved.size());
        assertNull(resolved.get(0).sha256(), "an unknown digest stays unknown; it is never an invented one");
    }

    @Test void aMatchingDigestIsAcceptedRegardlessOfCase() throws IOException {
        Path file = write("same.txt", "same bytes");
        var rows = List.of(row(file, "same.txt", "text/plain", "file", Files.size(file),
            sha256(file).toUpperCase(java.util.Locale.ROOT)));

        assertEquals(1, RunAttachments.resolve(rows, root, "fixture").size());
    }

    @Test void aChangedFileIsRefusedInsteadOfBecomingATextTurn() throws IOException {
        Path file = write("swapped.txt", "not what was admitted");
        var rows = List.of(row(file, "swapped.txt", "text/plain", "file", Files.size(file), "0".repeat(64)));

        assertEquals("attachment_digest_mismatch", reasonOf(rows));
    }

    @Test void aMissingFileIsRefusedBeforeALaunch() throws IOException {
        Path file = write("gone.txt", "deleted");
        var rows = List.of(row(file, "gone.txt", "text/plain", "file", Files.size(file), sha256(file)));
        Files.delete(file);

        var refused = assertThrows(RunAttachments.Refused.class, () -> RunAttachments.resolve(rows, root, "fixture"));

        assertEquals("attachment_missing", refused.reason);
        assertTrue(refused.getMessage().contains("gone.txt"),
            "the token is for the run outcome; the file name belongs in the message");
    }

    @Test void aDirectoryWhereTheFileShouldBeIsRefusedAsMissing() throws IOException {
        Path directory = root.resolve("folder.txt");
        Files.createDirectory(directory);
        var rows = List.of(row(directory, "folder.txt", "text/plain", "file", 0, null));

        assertEquals("attachment_missing", reasonOf(rows));
    }

    @Test void aTruncatedFileIsRefusedBySize() throws IOException {
        Path file = write("cut.txt", "short");
        var rows = List.of(row(file, "cut.txt", "text/plain", "file", 4096, null));

        assertEquals("attachment_size_mismatch", reasonOf(rows));
    }

    @Test void aKeyOutsideTheRootIsRefusedEvenWhenItExists() throws IOException {
        Path outside = root.getParent().resolve("outside.txt");
        Files.writeString(outside, "not this run's file", StandardCharsets.UTF_8);

        var rows = List.of(row(Path.of("../outside.txt"), "outside.txt", "text/plain", "file",
            Files.size(outside), null));

        assertEquals("attachment_path_outside_root", reasonOf(rows));
    }

    @Test void anUnknownKindTokenIsRefused() throws IOException {
        Path file = write("blob.bin", "blob");
        var rows = List.of(row(file, "blob.bin", "application/octet-stream", "video", Files.size(file), null));

        assertEquals("attachment_kind_unknown", reasonOf(rows));
    }

    @Test void aDisplayNameThatIsNotOneSegmentIsRefused() throws IOException {
        Path file = write("real.txt", "real");
        var rows = List.of(row(file, "..", "text/plain", "file", Files.size(file), null));

        assertEquals("attachment_name_invalid", reasonOf(rows));
    }

    @Test void aDisplayNameWithASeparatorIsRefused() throws IOException {
        Path file = write("real.txt", "real");
        var rows = List.of(row(file, "../real.txt", "text/plain", "file", Files.size(file), null));

        assertEquals("attachment_name_invalid", reasonOf(rows));
    }

    @Test void anUnconfiguredRootRefusesEveryTurnWithFiles() throws IOException {
        Path file = write("real.txt", "real");
        var rows = List.of(row(file, "real.txt", "text/plain", "file", Files.size(file), null));

        assertEquals("attachment_root_unconfigured", reasonOf(rows, null));
    }

    @Test void aRelativeRootIsNotARoot() throws IOException {
        Path file = write("real.txt", "real");
        var rows = List.of(row(file, "real.txt", "text/plain", "file", Files.size(file), null));

        assertEquals("attachment_root_unconfigured", reasonOf(rows, Path.of("relative-root")));
    }

    @Test void theFirstBadRowDecidesTheReasonAndNoFileIsPartlyResolved() throws IOException {
        Path good = write("good.txt", "good");
        var rows = List.of(
            row(good, "good.txt", "text/plain", "file", Files.size(good), null),
            row(root.resolve("never-written.txt"), "never-written.txt", "text/plain", "file", 1, null));

        assertEquals("attachment_missing", reasonOf(rows));
    }

    private String reasonOf(List<Attachment> rows) {
        return reasonOf(rows, root);
    }

    private static String reasonOf(List<Attachment> rows, Path root) {
        var refused = assertThrows(RunAttachments.Refused.class,
            () -> RunAttachments.resolve(rows, root, "fixture"));
        return refused.reason;
    }

    private Path write(String name, String content) throws IOException {
        return Files.writeString(root.resolve(name), content, StandardCharsets.UTF_8);
    }

    private static Attachment row(Path file, String fileName, String mime, String kind, long sizeBytes,
                                  String sha256) {
        return new Attachment(UUID.randomUUID(), UUID.randomUUID(), 0, UUID.randomUUID(), file.toString(),
            fileName, mime, sizeBytes, kind, sha256);
    }

    private static String sha256(Path file) throws IOException {
        try (var bytes = Files.newInputStream(file)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[4096];
            int read;
            while ((read = bytes.read(buffer)) > 0) digest.update(buffer, 0, read);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
