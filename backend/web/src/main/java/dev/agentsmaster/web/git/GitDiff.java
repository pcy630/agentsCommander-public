package dev.agentsmaster.web.git;

/**
 * One file's diff, already reduced to what the panel renders.
 *
 * <p>{@code binary} and {@code truncated} are separate flags rather than marker text inside
 * {@code text} because the panel must not have to parse git's prose to decide whether to draw a patch.
 *
 * @param path      the path the caller asked about, relative to the work tree
 * @param staged    whether this is the index diff ({@code --cached}) or the work tree diff
 * @param text      the unified patch, empty for a binary file and for a file with no diff
 * @param binary    git reported a binary file, or the output contained a NUL byte
 * @param truncated the patch was cut at a line boundary because it exceeded the byte budget
 */
public record GitDiff(String path, boolean staged, String text, boolean binary, boolean truncated) {

    public GitDiff {
        if (path == null) throw new IllegalArgumentException("path");
        if (text == null) throw new IllegalArgumentException("text");
    }
}
