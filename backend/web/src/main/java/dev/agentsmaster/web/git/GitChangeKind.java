package dev.agentsmaster.web.git;

/**
 * The one classification the changes panel needs, derived from the two status letters git reports.
 *
 * <p>It is a single value rather than the two raw letters because the panel groups by meaning: a file
 * deleted in the index and re-created in the work tree is still "deleted" to a reader, and a rename is
 * never rendered as "modified plus a mystery new path".
 */
public enum GitChangeKind {
    ADDED,
    MODIFIED,
    DELETED,
    RENAMED,
    COPIED,
    TYPE_CHANGED,
    UNMERGED,
    UNTRACKED
}
