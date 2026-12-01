package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.runtime.provider.ProviderRegistry;

/**
 * Which registered provider a new conversation runs on (design §6.1).
 *
 * <p>The registry lists what this deployment supports; it is not a probe of an executable or an account.
 * The user's explicit choice wins, the project's stored default is the fallback, and having neither is a
 * client error: guessing a vendor is how a project ends up pointing at a CLI nobody chose.
 */
public final class ProviderSelection {

    private ProviderSelection() {}

    /**
     * @param explicit       the provider the form sent, possibly absent
     * @param projectDefault the project's stored default, possibly absent
     * @return the chosen registered provider id
     * @throws RepositoryException {@code INVALID_REQUEST} when nothing was chosen or the choice is not
     *                             registered — never a silent fallback to another provider
     */
    public static String resolve(String explicit, String projectDefault, ProviderRegistry registry) {
        String chosen = firstPresent(explicit, projectDefault);
        if (chosen == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        RequestLimits.text(chosen, 100);
        if (registry == null || registry.find(chosen).isEmpty())
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return chosen;
    }

    private static String firstPresent(String explicit, String projectDefault) {
        if (explicit != null && !explicit.isBlank()) return explicit.trim();
        if (projectDefault != null && !projectDefault.isBlank()) return projectDefault.trim();
        return null;
    }
}
