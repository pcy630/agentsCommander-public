package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Turns the string a client typed into the directory a project really is (defects 5a).
 *
 * <p>The old implementation collapsed five different failures into one {@code INVALID_REQUEST}, so the
 * console could only say "请求内容不合法" — including for the actual production case, a path with a typo
 * that simply does not exist. Each failure now names itself.
 *
 * <p>{@code createMissing} makes the form mean "create this project" instead of "register a directory that
 * already exists". It is bounded by the one configured root ({@code agentsmaster.projects.dir}): without a
 * bound, this endpoint would create arbitrary directories anywhere the service account can write, which is
 * not a feature anybody asked for. The check is a normalised prefix test — no symlink walk — because the
 * root is operator-configured and the caller is the single console account.
 */
@Component
public final class ProjectDirectoryService {

    /** The one root a missing directory may be created under; null when the deployment configured none. */
    private final Path root;

    public ProjectDirectoryService(@Value("${agentsmaster.projects.dir:}") String directory) {
        this.root = directory == null || directory.isBlank() ? null
            : Path.of(directory).toAbsolutePath().normalize();
    }

    /** For tests and for an assembly that has no import root: creation is then refused, registration is not. */
    public static ProjectDirectoryService withoutRoot() { return new ProjectDirectoryService(""); }

    public Path resolve(String raw, boolean createMissing) {
        Path requested = requested(raw);
        try {
            return PhysicalDirectory.of(requested);
        } catch (NoSuchFileException absent) {
            if (!createMissing) throw new RepositoryException(ErrorCode.DIRECTORY_NOT_FOUND);
            return create(requested);
        } catch (NotDirectoryException notDirectory) {
            throw new RepositoryException(ErrorCode.DIRECTORY_NOT_A_DIRECTORY);
        } catch (AccessDeniedException denied) {
            throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
        } catch (IOException unresolved) {
            // A path that exists but cannot be resolved (a broken link, a permissions surprise on a parent)
            // is not "not found": it cannot become an identity either way.
            throw new RepositoryException(ErrorCode.DIRECTORY_NOT_FOUND);
        }
    }

    private static Path requested(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 4096)
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        try {
            return Path.of(raw).toAbsolutePath();
        } catch (InvalidPathException invalid) {
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        }
    }

    /**
     * One folder name under the configured root (defect 4), observed without creating anything.
     *
     * @param folderName the name the server accepted, trimmed
     * @param target     the normalised path under the configured root
     * @param canonical  the physical directory when it exists; null when the folder is absent
     */
    public record LocalFolder(String folderName, Path target, Path canonical) {
        public boolean exists() { return canonical != null; }
    }

    /**
     * Answers what one folder name is right now. It never creates the root, the folder or a project: the
     * console decides between "create" and "open" from this answer, so a look must not change the world.
     *
     * <p>The name is one path segment, never a path: joining a client-supplied string that contains a
     * separator, is absolute, or walks upwards would let the form reach outside the operator's root even
     * though the root itself is configured. The configured root may be missing in an assembly that did not
     * provision it, which is reported as unreadable rather than conjured into existence.
     *
     * @throws RepositoryException {@code DIRECTORY_NAME_INVALID} for a name that is not one plain segment,
     *     {@code DIRECTORY_OUTSIDE_ROOT} when no root is configured or a link escapes it,
     *     {@code DIRECTORY_UNREADABLE} for a missing/unreadable root or folder,
     *     {@code DIRECTORY_NOT_A_DIRECTORY} when the name is a regular file
     */
    public LocalFolder inspectLocal(String folderName) {
        String name = folderName(folderName);
        Path configured = configuredRoot();
        Path target = configured.resolve(name).normalize();
        if (target.equals(configured) || !target.startsWith(configured))
            throw new RepositoryException(ErrorCode.DIRECTORY_OUTSIDE_ROOT);

        // The real root is resolved on every call: the configured path may itself be a link, and the only
        // reliable boundary is the physical directory it names.
        Path realRoot = readableRoot(configured);
        if (!Files.exists(target)) return new LocalFolder(name, target, null);

        Path canonical = realDirectory(target);
        if (!canonical.startsWith(realRoot))
            throw new RepositoryException(ErrorCode.DIRECTORY_OUTSIDE_ROOT);
        return new LocalFolder(name, target, canonical);
    }

    /** The physical directory and whether this request actually created it. */
    public record LocalCreation(Path canonical, boolean created) {}

    /** Creates a missing folder without silently adopting one that appeared after inspection. */
    public Path createLocal(LocalFolder folder) {
        LocalCreation creation = createLocalResult(folder);
        if (!folder.exists() && !creation.created())
            throw new RepositoryException(ErrorCode.DIRECTORY_CONFIRMATION_REQUIRED);
        return creation.canonical();
    }

    /**
     * Re-resolves the final physical identity and reports creation as a fact, so the controller can
     * distinguish a registered racing project from an existing folder that still needs confirmation.
     */
    public LocalCreation createLocalResult(LocalFolder folder) {
        Path realRoot = readableRoot(configuredRoot());
        boolean created = false;
        if (folder.canonical() == null) {
            try {
                Files.createDirectory(folder.target());
                created = true;
            } catch (FileAlreadyExistsException appeared) {
                // Creation lost a race (or a broken link sits there): resolve below like any existing entry.
            } catch (AccessDeniedException denied) {
                throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
            } catch (IOException failed) {
                throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
            }
        }

        // Re-resolve even an already-known folder: it may have been replaced between inspection and this
        // write, and the identity must be the directory that is actually there, not the one that was there.
        Path canonical = realDirectory(folder.target());
        if (!canonical.startsWith(realRoot))
            throw new RepositoryException(ErrorCode.DIRECTORY_OUTSIDE_ROOT);
        return new LocalCreation(canonical, created);
    }

    /**
     * One folder name, and nothing that could be read as a path: no separators on either platform, no NUL,
     * no {@code .} or {@code ..}, no absolute path, exactly one segment. Leading and trailing whitespace is
     * trimmed rather than rejected, because the field is a name a person typed; inner spaces and non-Latin
     * names are ordinary folder names and stay allowed.
     */
    private static String folderName(String raw) {
        if (raw == null) throw new RepositoryException(ErrorCode.DIRECTORY_NAME_INVALID);
        String name = raw.trim();
        if (name.isEmpty() || name.length() > 255
            || name.indexOf('\0') >= 0 || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
            || name.equals(".") || name.equals(".."))
            throw new RepositoryException(ErrorCode.DIRECTORY_NAME_INVALID);
        try {
            Path candidate = Path.of(name);
            if (candidate.isAbsolute() || candidate.getNameCount() != 1)
                throw new RepositoryException(ErrorCode.DIRECTORY_NAME_INVALID);
        } catch (InvalidPathException invalid) {
            throw new RepositoryException(ErrorCode.DIRECTORY_NAME_INVALID);
        }
        return name;
    }

    private Path configuredRoot() {
        if (root == null) throw new RepositoryException(ErrorCode.DIRECTORY_OUTSIDE_ROOT);
        return root;
    }

    /**
     * The physical root the configured path names. A root that was never provisioned is not created here:
     * silently making an operator's mount point would hide a deployment mistake behind an empty project.
     */
    private static Path readableRoot(Path configured) {
        try {
            if (!Files.isDirectory(configured)) throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
            Path real = configured.toRealPath();
            if (!Files.isReadable(real)) throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
            return real;
        } catch (AccessDeniedException denied) {
            throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
        } catch (IOException failed) {
            throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
        }
    }

    /** The physical directory an existing entry names; a file, a vanished entry or an unreadable one is not. */
    private static Path realDirectory(Path target) {
        try {
            Path real = target.toRealPath();
            if (!Files.isDirectory(real)) throw new RepositoryException(ErrorCode.DIRECTORY_NOT_A_DIRECTORY);
            if (!Files.isReadable(real)) throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
            return real;
        } catch (NoSuchFileException absent) {
            throw new RepositoryException(ErrorCode.DIRECTORY_NOT_FOUND);
        } catch (AccessDeniedException denied) {
            throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
        } catch (IOException failed) {
            throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
        }
    }

    private Path create(Path requested) {
        Path target = requested.normalize();
        if (root == null || !target.startsWith(root) || target.equals(root))
            throw new RepositoryException(ErrorCode.DIRECTORY_OUTSIDE_ROOT);
        try {
            Files.createDirectories(target);
            return PhysicalDirectory.of(target);
        } catch (java.nio.file.FileAlreadyExistsException exists) {
            // A component of the path is a file: the directory can never be created there.
            throw new RepositoryException(ErrorCode.DIRECTORY_NOT_A_DIRECTORY);
        } catch (AccessDeniedException denied) {
            throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
        } catch (IOException failed) {
            throw new RepositoryException(ErrorCode.DIRECTORY_UNREADABLE);
        }
    }
}
