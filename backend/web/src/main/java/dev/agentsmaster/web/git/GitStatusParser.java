package dev.agentsmaster.web.git;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns the raw {@code git status --porcelain=v2 -z --untracked-files=all} stream into {@link GitChange}s.
 *
 * <p><b>Why NUL and not lines.</b> Under {@code -z} git terminates every field with NUL, which is the only
 * byte that cannot appear in a path. A path may legally contain a space, a newline or any other byte, so a
 * line-oriented parse would silently turn one such file into two bogus changes. This parser therefore
 * consumes NUL-delimited tokens and keeps one index across records: in a type-2 (rename/copy) record the
 * original path is the token <em>after</em> the record, not a field on the same line.
 *
 * <p><b>Why malformed records are skipped instead of thrown.</b> The header layout is git's, not ours; a
 * future git that adds a field should degrade the panel rather than fail the whole request. The same
 * tolerance covers the ignored {@code !} records, which are dropped because the panel never shows them.
 */
public final class GitStatusParser {

    /** The record header lengths, counted as "fields including the trailing path". */
    private static final int ORDINARY_FIELDS = 9;
    private static final int RENAME_FIELDS = 10;
    private static final int UNMERGED_FIELDS = 11;

    private GitStatusParser() {}

    /**
     * Parses one status stream. Never throws on content: anything unreadable is left out.
     *
     * @param head       the resolved {@code HEAD}, {@code null} before the first commit
     * @param revision   the commit count of {@code HEAD}, {@code 0} when unknown
     * @param observedAt the instant the command was started
     * @param truncated  whether the caller stopped reading early; carried through unchanged
     * @param raw        the command's stdout, possibly {@code null} or empty for a clean tree
     */
    public static GitStatus parse(String head, long revision, Instant observedAt, boolean truncated, String raw) {
        var changes = new ArrayList<GitChange>();
        if (raw != null && !raw.isEmpty()) {
            var tokens = splitOnNul(raw);
            int i = 0;
            while (i < tokens.size()) {
                var token = tokens.get(i++);
                if (token.isEmpty()) continue;
                switch (token.charAt(0)) {
                    case '1' -> readOrdinary(token, changes);
                    case '2' -> {
                        // Consume the following token even when this record turns out to be malformed,
                        // otherwise the original path would be re-read as a record and parsed as garbage.
                        if (i < tokens.size()) readRename(token, tokens.get(i++), changes);
                    }
                    case 'u' -> readUnmerged(token, changes);
                    case '?' -> readUntracked(token, changes);
                    case '!' -> { }
                    default -> { }
                }
            }
        }
        return new GitStatus(head, revision, observedAt, truncated, changes);
    }

    private static void readOrdinary(String token, List<GitChange> changes) {
        var fields = fields(token, ORDINARY_FIELDS);
        if (fields == null || !isStatusPair(fields[1])) return;
        changes.add(change(fields[1], fields[8], null, classify(fields[1])));
    }

    private static void readRename(String token, String originalPath, List<GitChange> changes) {
        var fields = fields(token, RENAME_FIELDS);
        if (fields == null || !isStatusPair(fields[1]) || originalPath.isEmpty()) return;
        changes.add(change(fields[1], fields[9], originalPath, classify(fields[1])));
    }

    private static void readUnmerged(String token, List<GitChange> changes) {
        var fields = fields(token, UNMERGED_FIELDS);
        if (fields == null || !isStatusPair(fields[1])) return;
        var path = fields[10];
        if (path.isEmpty()) return;
        changes.add(new GitChange(path, null, fields[1].charAt(0), fields[1].charAt(1),
            GitChangeKind.UNMERGED));
    }

    private static void readUntracked(String token, List<GitChange> changes) {
        // "? <path>". The path may contain spaces, so everything after the single separating space is it.
        if (token.length() < 3 || token.charAt(1) != ' ') return;
        changes.add(change("??", token.substring(2), null, GitChangeKind.UNTRACKED));
    }

    private static GitChange change(String xy, String path, String originalPath, GitChangeKind kind) {
        return new GitChange(path, originalPath, xy.charAt(0), xy.charAt(1), kind);
    }

    /**
     * The kind, from git's two letters. Conflict and untracked never reach this method: they are decided by
     * the record type, before the letters are looked at. Rename wins over delete because git reports a
     * rename as {@code R} on the index side; the rest is the first letter that says something.
     */
    private static GitChangeKind classify(String xy) {
        char x = xy.charAt(0);
        char y = xy.charAt(1);
        if (x == 'R') return GitChangeKind.RENAMED;
        if (x == 'C') return GitChangeKind.COPIED;
        if (x == 'D' || y == 'D') return GitChangeKind.DELETED;
        if (x == 'A' || y == 'A') return GitChangeKind.ADDED;
        if (x == 'T' || y == 'T') return GitChangeKind.TYPE_CHANGED;
        return GitChangeKind.MODIFIED;
    }

    /** A status pair is exactly two letters; anything else means the record header is not what we expect. */
    private static boolean isStatusPair(String xy) {
        return xy.length() == 2 && xy.indexOf(' ') < 0;
    }

    /**
     * Splits a record into {@code count} fields, the last of which is the remainder of the token. Splitting
     * with a limit is required: the path is last and may contain spaces, so an unbounded split would return
     * more fields than the header has.
     */
    private static String[] fields(String token, int count) {
        var parts = new String[count];
        int from = 0;
        for (int i = 0; i < count - 1; i++) {
            int space = token.indexOf(' ', from);
            if (space < 0) return null;
            parts[i] = token.substring(from, space);
            from = space + 1;
        }
        parts[count - 1] = token.substring(from);
        return parts;
    }

    private static List<String> splitOnNul(String raw) {
        var tokens = new ArrayList<String>();
        int from = 0;
        for (int i = 0; i < raw.length(); i++) {
            if (raw.charAt(i) == '\0') {
                tokens.add(raw.substring(from, i));
                from = i + 1;
            }
        }
        // A trailing NUL leaves nothing behind; a missing one (the last record) still has to be read.
        if (from < raw.length()) tokens.add(raw.substring(from));
        return tokens;
    }
}
