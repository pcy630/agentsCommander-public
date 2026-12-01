package dev.agentsmaster.web.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Proof of {@link GitStatusParser} against hand-built porcelain v2 streams.
 *
 * <p>No process and no repository here: the interesting cases (a newline inside a path, a rename split across
 * two NUL tokens, a header from a future git) cannot be produced reliably by a real repository, and the parser
 * is exactly the layer that has to survive them.
 */
class GitStatusParserTest {

    private static final Instant AT = Instant.parse("2026-10-21T09:00:00Z");

    private static GitStatus parse(String raw) {
        return GitStatusParser.parse("a".repeat(40), 7, AT, false, raw);
    }

    private static GitChange change(GitStatus status, String path) {
        var found = status.changes().stream().filter(c -> c.path().equals(path)).findFirst();
        assertTrue(found.isPresent(), () -> "no change for " + path + " in " + status.changes());
        return found.get();
    }

    /** A work tree modification: the index side is untouched ('.'), the work tree side is 'M'. */
    @Test void ordinaryWorkTreeModification() {
        var status = parse("1 .M N... 100644 100644 100644 aaa bbb notes.txt\0");
        var change = change(status, "notes.txt");
        assertEquals(GitChangeKind.MODIFIED, change.kind());
        assertEquals('.', change.staged());
        assertEquals('M', change.unstaged());
        assertNull(change.originalPath());
    }

    /** The two letters must stay on their own sides; a staged edit is 'M' on the left, not the right. */
    @Test void stagedModificationKeepsSidesApart() {
        var change = change(parse("1 M. N... 100644 100644 100644 aaa bbb staged.txt\0"), "staged.txt");
        assertEquals('M', change.staged());
        assertEquals('.', change.unstaged());
        assertEquals(GitChangeKind.MODIFIED, change.kind());
    }

    /** A partially staged file is one entry with two sides, not two entries. */
    @Test void partialStageReportsBothSides() {
        var status = parse("1 MM N... 100644 100644 100644 aaa bbb both.txt\0");
        assertEquals(1, status.changes().size());
        var change = change(status, "both.txt");
        assertEquals('M', change.staged());
        assertEquals('M', change.unstaged());
    }

    /**
     * The original path is the token after the record, which is the whole point of keeping one index across
     * tokens: reading it as a field of the same line would leave it behind and re-parse it as a record.
     */
    @Test void renameCarriesOriginalPathFromTheNextToken() {
        var status = parse("2 R. N... 100644 100644 100644 aaa bbb R100 new name.txt\0old name.txt\0"
            + "? after-rename.txt\0");
        var change = change(status, "new name.txt");
        assertEquals(GitChangeKind.RENAMED, change.kind());
        assertEquals("old name.txt", change.originalPath());
        assertEquals(2, status.changes().size(), "the token after the original path must start a new record");
        assertEquals(GitChangeKind.UNTRACKED, change(status, "after-rename.txt").kind());
    }

    /** A copy is 'C' on the index side and also carries an original path. */
    @Test void copyIsCopied() {
        var change = change(parse("2 C. N... 100644 100644 100644 aaa bbb C075 copy.txt\0source.txt\0"),
            "copy.txt");
        assertEquals(GitChangeKind.COPIED, change.kind());
        assertEquals("source.txt", change.originalPath());
    }

    /** Deletion is recognised from either side: staged-only, work-tree-only, or both. */
    @Test void deleteFromEitherSide() {
        assertEquals(GitChangeKind.DELETED,
            change(parse("1 D. N... 100644 000000 000000 aaa 000000 gone.txt\0"), "gone.txt").kind());
        assertEquals(GitChangeKind.DELETED,
            change(parse("1 .D N... 100644 100644 000000 aaa bbb gone.txt\0"), "gone.txt").kind());
        assertEquals(GitChangeKind.DELETED,
            change(parse("1 DD N... 100644 000000 000000 aaa 000000 gone.txt\0"), "gone.txt").kind());
    }

    @Test void addedFile() {
        var change = change(parse("1 A. N... 000000 100644 100644 000000 aaa fresh.txt\0"), "fresh.txt");
        assertEquals(GitChangeKind.ADDED, change.kind());
        assertEquals('A', change.staged());
    }

    /** A mode change (exec bit, symlink swap) is its own kind so the panel does not draw it as an edit. */
    @Test void typeChange() {
        assertEquals(GitChangeKind.TYPE_CHANGED,
            change(parse("1 .T N... 100644 100644 100644 aaa bbb run.sh\0"), "run.sh").kind());
    }

    /** A conflict is decided by the record type {@code u}, and its letters are git's stage codes. */
    @Test void conflictIsUnmerged() {
        var change = change(
            parse("u UU N... 100644 100644 100644 100644 aaa bbb ccc conflicted.txt\0"), "conflicted.txt");
        assertEquals(GitChangeKind.UNMERGED, change.kind());
        assertEquals('U', change.staged());
        assertEquals('U', change.unstaged());
    }

    /** An untracked entry has no side at all, which is why both letters are '?'. */
    @Test void untrackedIsQuestionMarks() {
        var change = change(parse("? fresh file.txt\0"), "fresh file.txt");
        assertEquals(GitChangeKind.UNTRACKED, change.kind());
        assertEquals('?', change.staged());
        assertEquals('?', change.unstaged());
    }

    /** Ignored entries are dropped: the panel never shows them and they must not inflate the count. */
    @Test void ignoredEntriesAreDropped() {
        var status = parse("! node_modules/\0! build\0? kept.txt\0");
        assertEquals(1, status.changes().size());
        assertEquals("kept.txt", status.changes().get(0).path());
    }

    /** Spaces and non-ASCII bytes survive because the path is everything after the last header field. */
    @Test void pathsMayContainSpacesAndChinese() {
        var status = parse("1 .M N... 100644 100644 100644 aaa bbb 文档 目录/报 告.md\0");
        assertEquals("文档 目录/报 告.md", status.changes().get(0).path());
    }

    /** Under {@code -z} a newline is an ordinary byte: splitting on lines would invent a second change. */
    @Test void pathMayContainNewline() {
        var status = parse("? line\nbreak.txt\0? plain.txt\0");
        assertEquals(2, status.changes().size());
        assertEquals("line\nbreak.txt", status.changes().get(0).path());
        assertEquals("plain.txt", status.changes().get(1).path());
    }

    /**
     * Garbage from a future git must degrade the panel, not fail the request: the good records around the
     * bad one still have to arrive.
     */
    @Test void malformedRecordsAreSkipped() {
        var status = parse("1 .M N... 100644\0"
            + "X unknown record\0"
            + "7 ? what\0"
            + "1 .M\0"
            // A type-2 header with too few fields: its following token is still consumed as the original path,
            // so the stream stays aligned even though the record itself is dropped.
            + "2 R. N... 100644 100644\0orphan-original\0"
            + "? survived.txt\0");
        assertEquals(1, status.changes().size());
        assertEquals("survived.txt", status.changes().get(0).path());
    }

    /** An empty or null stream is a clean tree, not a parse error. */
    @Test void emptyStreamIsClean() {
        assertTrue(parse("").clean());
        assertTrue(GitStatusParser.parse(null, 0, AT, false, "").clean());
    }

    /** A truncated snapshot may have lost the change the caller wants, so it must never read as clean. */
    @Test void truncatedSnapshotIsNeverClean() {
        var status = GitStatusParser.parse(null, 0, AT, true, "");
        assertFalse(status.clean());
        assertTrue(status.changes().isEmpty());
    }

    /** The snapshot is immutable once handed out: a caller cannot edit the cached list behind the cache. */
    @Test void changesAreCopied() {
        var status = parse("? one.txt\0");
        var mutable = new java.util.ArrayList<GitChange>();
        var built = new GitStatus("head", 1, AT, false, mutable);
        mutable.add(new GitChange("two.txt", null, '.', 'M', GitChangeKind.MODIFIED));
        assertEquals(List.of(), built.changes());
        assertNotNull(status.changes().get(0));
    }
}
