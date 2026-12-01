package dev.agentsmaster.web.git;

import java.nio.file.Path;
import java.util.UUID;

/**
 * Where a conversation's files live. The git layer knows nothing about projects, databases or storage
 * layout; it only needs the directory, so the lookup is injected instead of imported.
 *
 * <p>Contract for an implementation:
 *
 * <ul>
 *   <li>Return the absolute directory of the conversation's project, or {@code null} when the
 *       conversation has none (unknown id, deleted project, project without a directory). {@code null}
 *       is the normal answer for "not configured" and is reported to the client as
 *       {@link ProjectGitException.Code#NOT_A_REPOSITORY}.</li>
 *   <li>Throw {@link ProjectGitException} only for a failure that is not "there is nothing here" — for
 *       example a repository that cannot be read. The git layer passes it through unchanged.</li>
 *   <li>The method must be cheap enough to call on every request: results are cached by the caller, but
 *       the lookup itself is not.</li>
 * </ul>
 */
public interface ProjectDirectories {

    /** The project directory of this conversation, or {@code null} when it has none. */
    Path directoryOf(UUID conversationId);
}
