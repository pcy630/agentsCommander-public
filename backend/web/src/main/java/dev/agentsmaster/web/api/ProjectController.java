package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import dev.agentsmaster.web.session.ServerSessionRef;
import dev.agentsmaster.web.imports.ProjectImportService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Projects are real directories (design §6): the list and the "register an existing directory" form.
 *
 * <p>Registration is idempotent on the canonical directory, because that path is the project's identity:
 * a second registration of the same worktree must return the same project, not create a second one that
 * would let two runs write the same files. Creating a project from a Git URL is the import card (T2.3);
 * it writes the same rows through the same repository, so the two routes cannot diverge.
 */
@RestController
public final class ProjectController {

    /**
     * The register form; {@code name} defaults to the directory's own file name.
     *
     * @param createMissing true means "create this project", false (or absent) means "register a directory
     *                      that already exists". It is only honoured under the configured projects root.
     */
    public record Register(String directory, String name, String providerId, String modelId, Boolean createMissing) {}

    /** The one mutable project field the console offers: its place in the rail. */
    public record Patch(Boolean pinned) {}

    /** The Git URL form; {@code branch} null means the remote's default branch. */
    public record Import(String url, String branch, String name, String providerId) {}

    private final ProjectRepository projects;
    private final ProjectImportService imports;
    private final ProviderRegistry providers;
    private final ProjectDirectoryService directories;
    private final ProjectDeletionService deletions;

    public ProjectController(ProjectRepository projects, ProjectImportService imports, ProviderRegistry providers,
                             ProjectDirectoryService directories, ProjectDeletionService deletions) {
        this.projects = projects;
        this.imports = imports;
        this.providers = providers;
        this.directories = directories;
        this.deletions = deletions;
    }

    /**
     * Creates a project from a Git URL (card T2.3).
     *
     * <p>It answers 202 with the operation, not 201 with a project: the project does not exist until the
     * clone finished and was renamed into place, and pretending otherwise would give the console a project
     * whose directory is still a temporary attempt.
     */
    @PostMapping("/api/projects")
    public ResponseEntity<ProjectImportService.ImportView> create(
            HttpServletRequest http,
            @RequestHeader("X-CSRF-Token") String csrf,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody Import body) {
        RequestLimits.text(csrf, 512);
        if (body == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        // The ref comes from the attributes the security boundary wrote for this request; the service
        // verifies the real session before it writes the operation.
        return ResponseEntity.accepted().body(imports.start(key,
            new ProjectImportService.Request(body.url(), body.branch(), body.name(), body.providerId()),
            ServerSessionRef.from(http)));
    }

    @GetMapping("/api/projects")
    public List<ApiView.ProjectView> list() {
        return projects.list().stream().map(ApiView.ProjectView::of).toList();
    }

    @GetMapping("/api/projects/{projectId}")
    public ApiView.ProjectView get(@PathVariable("projectId") UUID projectId) {
        return projects.find(projectId).map(ApiView.ProjectView::of)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
    }

    @PostMapping("/api/projects/register")
    public ResponseEntity<ApiView.ProjectView> register(@RequestHeader("X-CSRF-Token") String csrf,
                                                        @RequestBody Register body) {
        RequestLimits.text(csrf, 512);
        if (body == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        Path directory = directories.resolve(body.directory(), Boolean.TRUE.equals(body.createMissing()));

        // The directory is the identity, so a second registration answers the existing row before the rest
        // of the form is judged: a duplicate with a stale provider used to come back as 400, which told the
        // user their project was invalid when it was already there.
        var known = projects.findByDirectory(directory.toString());
        if (known.isPresent()) return ResponseEntity.ok(ApiView.ProjectView.of(known.get()));

        // A new project must start on a provider the form actually chose: there is no project default to
        // inherit yet, and picking one here is the F02 defect in a different place.
        String providerId = ProviderSelection.resolve(body.providerId(), null, providers);
        String modelId = optional(body.modelId(), 200);

        UUID projectId = UUID.randomUUID();
        String name = body.name() == null || body.name().isBlank()
            ? directory.getFileName() == null ? directory.toString() : directory.getFileName().toString()
            : body.name().trim();
        RequestLimits.text(name, 200);
        try {
            projects.insert(projectId, name, directory.toString(), null, providerId, modelId);
        } catch (org.springframework.dao.DuplicateKeyException raced) {
            // Two registrations of one directory: the unique index decides, and the loser reads the winner.
            return ResponseEntity.ok(projects.findByDirectory(directory.toString())
                .map(ApiView.ProjectView::of)
                .orElseThrow(() -> new RepositoryException(ErrorCode.STATE_CONFLICT)));
        }
        return ResponseEntity.status(201).body(projects.find(projectId).map(ApiView.ProjectView::of)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND)));
    }

    /**
     * Removes the project from the console. The directory on disk is not touched, and there is no parameter
     * that could ask for it: 204 with no body, because the project is gone rather than updated.
     */
    @DeleteMapping("/api/projects/{projectId}")
    public ResponseEntity<Void> delete(@PathVariable("projectId") UUID projectId,
                                       @RequestHeader("X-CSRF-Token") String csrf) {
        RequestLimits.text(csrf, 512);
        deletions.delete(projectId);
        return ResponseEntity.noContent().build();
    }

    /** Pins or unpins a project. The server owns the timestamp, so every browser sees one order. */
    @PatchMapping("/api/projects/{projectId}")
    public ApiView.ProjectView patch(@PathVariable("projectId") UUID projectId,
                                     @RequestHeader("X-CSRF-Token") String csrf,
                                     @RequestBody Patch body) {
        RequestLimits.text(csrf, 512);
        if (body == null || body.pinned() == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        projects.setPinned(projectId, body.pinned());
        return projects.find(projectId).map(ApiView.ProjectView::of)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
    }

    private static String optional(String value, int maximum) {
        if (value == null || value.isBlank()) return null;
        RequestLimits.text(value, maximum);
        return value.trim();
    }
}
