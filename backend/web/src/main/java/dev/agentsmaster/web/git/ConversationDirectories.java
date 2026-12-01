package dev.agentsmaster.web.git;

import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/**
 * Resolves a conversation to the directory its project actually lives in.
 *
 * <p>The conversation is the navigation unit the UI already has, and the project is what owns a real
 * path now, so this is a two-step lookup rather than a second registry. An unknown conversation and a
 * conversation whose project row is gone both return {@code null}: the git surface then reports
 * "not a repository" instead of inventing a directory or falling back to a legacy copy path.
 */
public final class ConversationDirectories implements ProjectDirectories {

    private final ConversationRepository conversations;
    private final ProjectRepository projects;

    public ConversationDirectories(ConversationRepository conversations, ProjectRepository projects) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.projects = Objects.requireNonNull(projects, "projects");
    }

    @Override public Path directoryOf(UUID conversationId) {
        if (conversationId == null) return null;
        var managed=conversations.managedDirectory(conversationId);
        if(managed.isPresent())return conversations.find(conversationId).map(c->Path.of(managed.get())).orElse(null);
        return conversations.find(conversationId)
            .flatMap(conversation -> projects.find(conversation.projectId()))
            .map(project -> Path.of(project.canonicalDirectory()))
            .orElse(null);
    }
}
