package dev.agentsmaster.persistence;

/**
 * The title a conversation earns from its first accepted message (defect 2, 2026-10-23).
 *
 * <p>It is a pure function on purpose: the rule is the only interesting part, and it is shared by the
 * admission transaction and by the tests. It is deliberately <b>not</b> a SQL function — V19..V27 never
 * dropped the legacy {@code session_title()} from V16, so defining it again would collide with a function
 * the archive path still owns.
 *
 * <p>Three decisions, each of which changes what a user sees:
 * <ul>
 *   <li><b>Whitespace is folded, not trimmed only.</b> A message that starts with an indented code block
 *       would otherwise spend its ten characters on spaces and show nothing.</li>
 *   <li><b>Ten Unicode code points, never bytes or chars.</b> Java's {@code substring} would split an emoji
 *       surrogate pair in half and put a replacement character in the sidebar.</li>
 *   <li><b>No ellipsis.</b> The list already truncates with CSS; a second marker in the stored title would
 *       appear in a tooltip and in exported history as if it were part of what the user typed.</li>
 * </ul>
 */
public final class ConversationTitle {

    /** The default prefix when a message normalises to nothing (only whitespace, or empty). */
    public static final String EMPTY = "新会话";

    /** How many code points a derived title keeps. */
    public static final int DEFAULT_MAX_CODE_POINTS = 10;

    private ConversationTitle() {}

    /**
     * The title of a message, or {@code null} when there is nothing to name the conversation with.
     *
     * <p>Null rather than an empty string because {@code conversation_title_present} refuses a blank title:
     * a caller that gets null must keep the placeholder instead of writing an empty name.
     */
    public static String of(String text) {
        return of(text, DEFAULT_MAX_CODE_POINTS);
    }

    public static String of(String text, int maxCodePoints) {
        if (maxCodePoints < 1) throw new IllegalArgumentException("maxCodePoints must be positive");
        if (text == null) return null;
        StringBuilder folded = new StringBuilder(text.length());
        boolean pendingSpace = false;
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                pendingSpace = folded.length() > 0;
                continue;
            }
            if (pendingSpace) {
                folded.append(' ');
                pendingSpace = false;
            }
            folded.appendCodePoint(codePoint);
        }
        if (folded.isEmpty()) return null;
        // Count code points, not chars: a title of ten emoji is ten characters to the person reading it and
        // twenty chars to String, and cutting at twenty would cut the fifth one in half.
        int end = folded.offsetByCodePoints(0, Math.min(maxCodePoints, folded.codePointCount(0, folded.length())));
        return folded.substring(0, end);
    }
}
