package dev.agentsmaster.web.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;

/**
 * The physical directory a path names (design §6, D-12).
 *
 * <p>A project <em>is</em> its directory, so its identity is the directory itself rather than the
 * spelling a client used to reach it. A symbolic link or a Windows junction and its target are one
 * project. Conversations of that project share the same files and execute independently.
 *
 * <p>There is deliberately no fallback to the normalised spelling when resolution fails. That fallback is
 * the duplication itself: it would store the alias as the identity and the next request through the target
 * would register the same files again.
 */
public final class PhysicalDirectory {

    private PhysicalDirectory() {}

    /**
     * @return the same directory with every link, junction and {@code ..} segment resolved
     * @throws IOException when the path does not exist, cannot be read, or is not a directory; the caller
     *     answers that with its own failure rather than storing the un-resolved spelling
     */
    public static Path of(Path candidate) throws IOException {
        Path real = candidate.toRealPath();
        if (!Files.isDirectory(real)) throw new NotDirectoryException(real.toString());
        return real;
    }
}
