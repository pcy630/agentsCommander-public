package dev.agentsmaster.adapter_api;

/**
 * What a reader observed about the end of a transport stream.
 *
 * <p>Three states, not a boolean. "The stream ended cleanly", "the stream broke before its end" and
 * "nobody looked" are three different facts, and folding the third into either of the others is how a run
 * gets credited with text it never produced. A driver that shuts the workbench's own pipe publishes
 * nothing; the executor then reads {@link #UNKNOWN}, never {@link #CLEAN}.
 *
 * <p>This is an output-completeness fact, not an agent signal: it can make the output incomplete, it can
 * never set an end reason.
 */
public enum EofState {

    /** The reader reached the end of an orderly stream. */
    CLEAN,

    /** The reader saw the stream break: a broken pipe, a failed read, or a frame past the size ceiling. */
    TRUNCATED,

    /** No reader observed the end. Absence of a fact is not evidence of a clean one. */
    UNKNOWN;

    /** Only {@link #TRUNCATED} proves lost text; {@link #UNKNOWN} means nobody observed the end. */
    public boolean clean() { return this == CLEAN; }

    /**
     * Reads the wire spelling without ever guessing upwards: an absent or unrecognised value is
     * {@link #UNKNOWN}, because a frame this build cannot parse is a fact it did not observe.
     */
    public static EofState parse(String text) {
        if (text == null || text.isBlank()) return UNKNOWN;
        return switch (text) {
            case "CLEAN" -> CLEAN;
            case "TRUNCATED" -> TRUNCATED;
            default -> UNKNOWN;
        };
    }
}
