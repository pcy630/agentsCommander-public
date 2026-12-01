package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Pure cursor/page-splitting proof: no database and no tool container is required. */
class DiffPageReaderTest {
    private static final UUID ARTIFACT = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-0000000000d2");
    private static final String SHA = "a".repeat(64);
    private static final int CHUNK = ArtifactRepository.MAX_CHUNK_BYTES;

    private static DiffPageReader reader(byte[] content, boolean diff, boolean truncated, List<String> warnings) {
        return new DiffPageReader(
            (actor, artifactId) -> new DiffPageReader.Artifact(content.length, SHA),
            (actor, artifactId, ordinal) -> {
                int offset = ordinal * CHUNK;
                return offset >= content.length ? null : Arrays.copyOfRange(content, offset, Math.min(content.length, offset + CHUNK));
            },
            (actor, artifactId) -> new DiffPageReader.Setting(diff, truncated, warnings));
    }

    private static String cursor(long offset) {
        String json = "{\"artifactId\":\"" + ARTIFACT + "\",\"sha256\":\"" + SHA + "\",\"byteOffset\":" + offset + "}";
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String readAll(DiffPageReader reader) {
        StringBuilder text = new StringBuilder();
        String cursor = null;
        long previous = -1;
        for (int page = 0; page < 10_000; page++) {
            var view = reader.page(ACTOR, ARTIFACT, cursor);
            text.append(view.text());
            if (view.nextCursor() == null) return text.toString();
            long offset = offsetOf(view.nextCursor());
            assertTrue(offset > previous, "the next offset must strictly increase");
            previous = offset;
            cursor = view.nextCursor();
        }
        throw new AssertionError("pagination never terminated");
    }

    private static long offsetOf(String cursor) {
        String json = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        int marker = json.indexOf("\"byteOffset\":");
        return Long.parseLong(json.substring(marker + "\"byteOffset\":".length(), json.length() - 1));
    }

    @Test void pagesReconstructTheExactArtifactBytesAndTerminate() {
        String content = String.join("", java.util.stream.IntStream.range(0, 5000)
            .mapToObj(index -> "line-%05d 内容 with 中文\n".formatted(index)).toList());
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length > DiffPageReader.MAX_PAGE_BYTES, "the fixture must span multiple pages");
        var reader = reader(bytes, true, false, List.of());
        assertEquals(content, readAll(reader), "concatenated pages equal the artifact bytes");
        var last = reader.page(ACTOR, ARTIFACT, cursor(bytes.length));
        assertEquals("", last.text());
        assertNull(last.nextCursor());
    }

    @Test void aPageIsCappedAt2000Lines() {
        String content = "a\n".repeat(3000);
        var reader = reader(content.getBytes(StandardCharsets.UTF_8), true, false, List.of());
        var first = reader.page(ACTOR, ARTIFACT, null);
        assertEquals(2000, first.text().split("\n", -1).length - 1, "exactly 2000 lines on the first page");
        assertNotNull(first.nextCursor(), "more lines remain");
        assertFalse(first.continuesLine(), "the page ends on a line boundary");
    }

    @Test void splitPrefersTheLastLineFeedWithinTheCap() {
        String content = ("y".repeat(199) + "\n").repeat(1000);
        var reader = reader(content.getBytes(StandardCharsets.UTF_8), true, false, List.of());
        var first = reader.page(ACTOR, ARTIFACT, null);
        assertTrue(first.text().endsWith("\n"));
        assertFalse(first.continuesLine());
        assertTrue(first.text().getBytes(StandardCharsets.UTF_8).length <= DiffPageReader.MAX_PAGE_BYTES);
    }

    @Test void aLineLongerThanTheCapSplitsAtACodePointWithContinuesLine() {
        String content = "汉".repeat(50000);
        var reader = reader(content.getBytes(StandardCharsets.UTF_8), true, false, List.of());
        var first = reader.page(ACTOR, ARTIFACT, null);
        assertTrue(first.continuesLine(), "a split inside one long line is flagged");
        assertEquals(43690, first.text().length(), "the page backs off to a whole code point");
        assertEquals("汉".repeat(43690), first.text());
        var second = reader.page(ACTOR, ARTIFACT, first.nextCursor());
        assertEquals("汉".repeat(6310), second.text());
        assertNull(second.nextCursor());
    }

    @Test void aBoundaryLandingInsideMultibyteContentNeverSplitsASequence() {
        // 3-byte code points guarantee the 128 KiB cap lands inside a sequence.
        String content = "x".repeat(7) + "€".repeat(60000);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        var reader = reader(bytes, true, false, List.of());
        var first = reader.page(ACTOR, ARTIFACT, null);
        assertTrue(first.text().getBytes(StandardCharsets.UTF_8).length <= DiffPageReader.MAX_PAGE_BYTES);
        assertEquals(content, readAll(reader));
    }

    @Test void truncatedAndWarningsDescribeTheWholeResultNotThePagination() {
        String content = "a\n".repeat(3000);
        var reader = reader(content.getBytes(StandardCharsets.UTF_8), true, true, List.of("OUTPUT_LIMIT"));
        var first = reader.page(ACTOR, ARTIFACT, null);
        var second = reader.page(ACTOR, ARTIFACT, first.nextCursor());
        assertTrue(first.truncated(), "truncation comes from the inspection result");
        assertTrue(second.truncated());
        assertEquals(List.of("OUTPUT_LIMIT"), first.warnings());
        assertNotNull(first.nextCursor(), "a non-final page is not a complete diff");
    }

    @Test void aCursorForAnotherArtifactOrHashIsRejected() {
        byte[] bytes = "hello\n".getBytes(StandardCharsets.UTF_8);
        var reader = reader(bytes, true, false, List.of());
        String otherArtifact = Base64.getUrlEncoder().withoutPadding().encodeToString(
            ("{\"artifactId\":\"" + UUID.randomUUID() + "\",\"sha256\":\"" + SHA + "\",\"byteOffset\":0}").getBytes(StandardCharsets.UTF_8));
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> reader.page(ACTOR, ARTIFACT, otherArtifact)).code());
        String otherHash = Base64.getUrlEncoder().withoutPadding().encodeToString(
            ("{\"artifactId\":\"" + ARTIFACT + "\",\"sha256\":\"" + "b".repeat(64) + "\",\"byteOffset\":0}").getBytes(StandardCharsets.UTF_8));
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> reader.page(ACTOR, ARTIFACT, otherHash)).code());
    }

    @Test void malformedOrOutOfRangeCursorsAreRejected() {
        byte[] bytes = "hello\n".getBytes(StandardCharsets.UTF_8);
        var reader = reader(bytes, true, false, List.of());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> reader.page(ACTOR, ARTIFACT, "not-base64!!")).code());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> reader.page(ACTOR, ARTIFACT, cursor(bytes.length + 1))).code());
    }

    @Test void aNonDiffArtifactIsRejected() {
        byte[] bytes = "hello\n".getBytes(StandardCharsets.UTF_8);
        var reader = reader(bytes, false, false, List.of());
        assertEquals(ErrorCode.INVALID_REQUEST, assertThrows(RepositoryException.class,
            () -> reader.page(ACTOR, ARTIFACT, null)).code());
    }
}
