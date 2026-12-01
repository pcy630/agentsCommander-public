package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.runner.catalog.ProviderCatalogDiscoveryService;
import dev.agentsmaster.runtime.provider.ProviderRegistry;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * The installed agent CLIs, as a static registry (design §8.3).
 *
 * <p>It replaces the capability/probe surface with a declaration: what each provider is and which product
 * approval modes it accepts, plus what the provider's own protocol <em>observed</em> about its models. The
 * read never waits for a CLI; the refresh starts a bounded, prompt-free observation in the background and
 * answers with a receipt, so a page render cannot be held open by a process.
 */
@RestController
public final class ProviderController {

    /** The refresh request: which project's CLI context to observe, and optionally which model. */
    public record CatalogRefresh(UUID projectId, String requestedModelId) {}

    /**
     * The refresh answer. It lives here rather than in {@link ApiView} because it is the only shape of this
     * endpoint; the contract is the same three fields.
     */
    public record CatalogRefreshView(String providerId, String state, UUID discoveryId) {}

    private final ProviderRegistry providers;
    private final ProjectRepository projects;
    private final ProviderCatalogDiscoveryService discovery;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public ProviderController(ProviderRegistry providers, ProjectRepository projects,
                              ProviderCatalogDiscoveryService discovery) {
        this.providers = providers;
        this.projects = projects;
        this.discovery = discovery;
    }

    @GetMapping("/api/providers")
    public ApiView.Providers list() {
        return new ApiView.Providers(providers.all().stream()
            .map(provider -> new ApiView.ProviderView(provider.descriptor().providerId(),
                provider.descriptor().displayName(), provider.descriptor().protocol(),
                provider.descriptor().executable(), provider.descriptor().supportedApprovalModes(),
                capabilityViews(provider.descriptor().capabilities()),
                provider.descriptor().capabilityBaselineVersion()))
            .toList());
    }

    /**
     * The declared capabilities as the console reads them, or null when the provider declares none.
     *
     * <p>Null and an empty map mean the same thing here — nothing was declared — and both are rendered as
     * "unknown" per key. The map is never completed with defaults: a fabricated {@code UNVERIFIED} row
     * would look like knowledge about this dialect.
     */
    private static java.util.Map<String, ApiView.ProviderCapabilityView> capabilityViews(
            java.util.Map<dev.agentsmaster.adapter_api.Capability, dev.agentsmaster.adapter_api.CapabilitySupport> declared) {
        if (declared == null || declared.isEmpty()) return null;
        var views = new java.util.LinkedHashMap<String, ApiView.ProviderCapabilityView>();
        declared.forEach((capability, support) -> views.put(capability.name(),
            new ApiView.ProviderCapabilityView(support.support().name(), support.detail())));
        return java.util.Map.copyOf(views);
    }

    /**
     * What this provider's protocol last said it can run, and what the discovery for this context is doing.
     *
     * <p>A catalog with {@code state=NOT_OBSERVED} is the honest answer before the first observation: the
     * console says so instead of inventing model names. {@code projectId} scopes the answer to that project's
     * CLI context — without it the deployment-wide observation is answered, which is what callers written
     * before project contexts still read. {@code modelId} narrows the thinking levels to that model's own,
     * so a model switch is never answered with another model's set.
     *
     * <p>An unknown provider is still 404 — that is a client mistake, not an absence of observation. An
     * unknown project is not: it has no observation yet, and that is what NOT_OBSERVED says.
     */
    @GetMapping("/api/providers/{providerId}/catalog")
    public ApiView.ProviderCatalogView catalog(@PathVariable("providerId") String providerId,
                                               @RequestParam(name = "projectId", required = false) UUID projectId,
                                               @RequestParam(name = "modelId", required = false) String modelId) {
        requireKnown(providerId);
        return view(discovery.read(providerId, projectId, modelId));
    }

    /**
     * Starts one bounded, prompt-free capability discovery for a project context.
     *
     * <p>Repeated requests for the same context merge into the running observation. Other probes queue
     * for an independent global probe permit; business runs do not hold that permit. The caller polls
     * the catalog read for the outcome; this endpoint never waits for the CLI.
     */
    @PostMapping("/api/providers/{providerId}/catalog/refresh")
    public ResponseEntity<CatalogRefreshView> refresh(@PathVariable("providerId") String providerId,
                                                      @RequestHeader("X-CSRF-Token") String csrf,
                                                      @RequestBody CatalogRefresh body) {
        RequestLimits.text(csrf, 512);
        if (body == null || body.projectId() == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        requireKnown(providerId);
        // A refresh for a project that does not exist would open a CLI in no directory at all; that is a
        // client mistake, answered like every other unknown project.
        projects.find(body.projectId()).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        String model = body.requestedModelId();
        if (model != null && !model.isBlank()) RequestLimits.text(model, 200);
        var receipt = discovery.refresh(providerId, body.projectId(),
            model == null || model.isBlank() ? null : model.trim());
        return ResponseEntity.status(202)
            .body(new CatalogRefreshView(providerId, receipt.state().name(), receipt.discoveryId()));
    }

    private void requireKnown(String providerId) {
        boolean known = providers.all().stream()
            .anyMatch(provider -> provider.descriptor().providerId().equals(providerId));
        if (!known) throw new RepositoryException(ErrorCode.NOT_FOUND);
    }

    private static ApiView.ProviderCatalogView view(ProviderCatalogDiscoveryService.Reading reading) {
        var catalog = reading.catalog();
        var facts = reading.diagnostics();
        var diagnostics = facts == null ? null : new ApiView.ProviderCatalogDiagnosticsView(
            facts.errorCode(), facts.checkedAt(), facts.executablePath(), facts.cliVersionSource(),
            facts.runtimeUser(), facts.configHome(), facts.profile(), facts.persistenceRoot());
        return ApiView.ProviderCatalogView.observed(reading.providerId(), reading.state().name(),
            reading.stale(), reading.error(), reading.modelId(),
            catalog == null ? null : catalog.cliVersion(),
            catalog == null ? null : catalog.source(),
            catalog == null ? null : catalog.observedAt(),
            // The view projects entries from an object body, so "nothing observed" is an empty object
            // rather than null; the null metadata above is what still says no observation exists.
            catalog == null ? JSON.createObjectNode() : catalog.body(), diagnostics);
    }
}
