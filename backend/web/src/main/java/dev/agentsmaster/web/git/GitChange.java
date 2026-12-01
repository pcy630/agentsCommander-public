package dev.agentsmaster.web.git;

/**
 * One entry of {@link GitStatus}, carrying git's two status letters verbatim next to the derived
 * {@link GitChangeKind}.
 *
 * <p>Both are kept because they answer different questions: the kind groups the panel, while
 * {@code staged}/{@code unstaged} say which side moved — {@code 'M'} there means the work tree differs
 * from the index, {@code '.'} means that side is untouched. {@code '?'} is used for an untracked entry,
 * which has no side at all.
 *
 * @param path         the path relative to the work tree root, exactly as git reported it
 * @param originalPath the pre-rename path; {@code null} for every kind except rename and copy
 * @param staged       the index status letter ({@code X})
 * @param unstaged     the work tree status letter ({@code Y})
 */
public record GitChange(String path, String originalPath, char staged, char unstaged, GitChangeKind kind) {

    public GitChange {
        if (path == null || path.isEmpty()) throw new IllegalArgumentException("path");
        if (kind == null) throw new IllegalArgumentException("kind");
    }
}
