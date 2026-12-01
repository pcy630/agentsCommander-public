package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Creating a project by folder name under the server's configured root (defect 4).
 *
 * <p>The form no longer asks for an absolute path: the deployment owns the prefix, so the client sends one
 * folder name and the server joins it to {@code agentsmaster.projects.dir}. The two calls are deliberately
 * separate. {@code inspect} answers what the name is right now and writes nothing; {@code create} acts on
 * that answer. A folder that already exists but no project claims is not adopted silently — adopting it
 * would make someone else's files part of a project the user did not name — so the caller has to confirm
 * with {@code acceptExisting}. A folder a project already claims is opened, not created: the project
 * identity is the physical directory, so that answer is idempotent.
 *
 * <p>Provider validation happens before the directory is made. An invalid form must not leave an empty
 * folder behind, which the old absolute-path route could do because it created the directory first.
 */
@RestController
public final class LocalProjectController {

    /** The form's only path input: one folder name under the configured root. */
    public record Inspect(String folderName) {}

    /**
     * @param name           the project name; the folder name when absent
     * @param acceptExisting confirms that an existing unregistered folder may be adopted
     */
    public record Create(String folderName, String name, String providerId, Boolean acceptExisting) {}

    private enum State { MISSING, EXISTS_UNREGISTERED, REGISTERED }

    private final ProjectDirectoryService directories;
    private final ProjectRepository projects;
    private final ProviderRegistry providers;

    public LocalProjectController(ProjectDirectoryService directories, ProjectRepository projects,
                                  ProviderRegistry providers) {
        this.directories = directories;
        this.projects = projects;
        this.providers = providers;
    }

    /** Answers the folder's state and creates nothing, so the form can render one of three actions. */
    @PostMapping("/api/projects/local/inspect")
    public ApiView.LocalDirectoryView inspect(@RequestHeader("X-CSRF-Token") String csrf,
                                              @RequestBody Inspect body) {
        RequestLimits.text(csrf, 512);
        if (body == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);

        ProjectDirectoryService.LocalFolder folder = directories.inspectLocal(body.folderName());
        if (!folder.exists())
            return new ApiView.LocalDirectoryView(State.MISSING.name(), folder.folderName(), null, null);

        String canonical = folder.canonical().toString();
        var known = projects.findByDirectory(canonical);
        return new ApiView.LocalDirectoryView(
            known.isPresent() ? State.REGISTERED.name() : State.EXISTS_UNREGISTERED.name(),
            folder.folderName(), canonical, known.map(ProjectRepository.Project::projectId).orElse(null));
    }

    /**
     * Creates the folder when it is missing and registers it, or opens the project already holding it.
     *
     * <p>The filesystem work is not wrapped in a transaction: when the directory was created and the insert
     * then fails, the directory stays (and a retry can register it), rather than being deleted behind a
     * rollback that only knows about rows. Two creations of one directory are settled by the unique index:
     * the loser reads the winner and answers 200 instead of a duplicate project.
     */
    @PostMapping("/api/projects/local")
    public ResponseEntity<ApiView.ProjectView> create(@RequestHeader("X-CSRF-Token") String csrf,
                                                      @RequestBody Create body) {
        RequestLimits.text(csrf, 512);
        if (body == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);

        ProjectDirectoryService.LocalFolder folder = directories.inspectLocal(body.folderName());
        if (folder.exists()) {
            var known = projects.findByDirectory(folder.canonical().toString());
            if (known.isPresent()) return ResponseEntity.ok(ApiView.ProjectView.of(known.get()));
            if (!Boolean.TRUE.equals(body.acceptExisting()))
                throw new RepositoryException(ErrorCode.DIRECTORY_CONFIRMATION_REQUIRED);
        }

        // A new project must start on a provider the form chose. This is judged before the directory is
        // created so an invalid form leaves nothing behind; an existing project ignores it entirely.
        String providerId = ProviderSelection.resolve(body.providerId(), null, providers);
        String name = projectName(body.name(), folder.folderName());

        var creation = directories.createLocalResult(folder);
        Path canonical = creation.canonical();
        if (!creation.created()) {
            var known = projects.findByDirectory(canonical.toString());
            if (known.isPresent()) return ResponseEntity.ok(ApiView.ProjectView.of(known.get()));
            if (!Boolean.TRUE.equals(body.acceptExisting()))
                throw new RepositoryException(ErrorCode.DIRECTORY_CONFIRMATION_REQUIRED);
        }
        UUID projectId = UUID.randomUUID();
        try {
            projects.insert(projectId, name, canonical.toString(), null, providerId, null);
        } catch (DuplicateKeyException raced) {
            // Two requests created the same folder: the unique index decides, and the loser reads the winner.
            return ResponseEntity.ok(projects.findByDirectory(canonical.toString())
                .map(ApiView.ProjectView::of)
                .orElseThrow(() -> new RepositoryException(ErrorCode.STATE_CONFLICT)));
        }
        return ResponseEntity.status(201).body(projects.find(projectId).map(ApiView.ProjectView::of)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND)));
    }

    private static String projectName(String requested, String folderName) {
        String name = requested == null || requested.isBlank() ? folderName : requested.trim();
        RequestLimits.text(name, 200);
        return name;
    }
}
