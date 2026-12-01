package dev.agentsmaster.web.api;

import dev.agentsmaster.domain.RunEndReason;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.MessageRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.ProviderCatalogRepository;
import dev.agentsmaster.persistence.RunEventRepository;
import dev.agentsmaster.persistence.TaskRunRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The wire shapes of the converged core API (refactor card T2.1).
 *
 * <p>They are deliberately flat and identical to the persisted fields: a view that renames or derives a
 * value becomes a second place where "the run's state" is decided, which is exactly what the single
 * authoritative projection forbids. Only {@link #run(TaskRunRepository.TaskRun)} chooses anything — it
 * omits the frozen selection, because a client that needs it reads the run's own detail, not a list.
 */
public final class ApiView {

    private ApiView() {}

    /** @param pinned true when the project sits in the rail's pinned block; the order itself is the list's */
    public record ProjectView(UUID projectId, String name, String canonicalDirectory, String origin,
                              String defaultProviderId, String defaultModelId, boolean pinned) {
        static ProjectView of(ProjectRepository.Project project) {
            return new ProjectView(project.projectId(), project.name(), project.canonicalDirectory(),
                project.origin(), project.defaultProviderId(), project.defaultModelId(),
                project.pinnedAt() != null);
        }
    }

    /**
     * One folder name resolved against the configured projects root (defect 4).
     *
     * @param state              MISSING, EXISTS_UNREGISTERED or REGISTERED — the server's answer, not a
     *                           guess derived from the string the user typed
     * @param canonicalDirectory the resolved physical path when the folder exists; null when it does not
     * @param projectId          the project already claiming this directory, set only for REGISTERED
     */
    public record LocalDirectoryView(String state, String folderName, String canonicalDirectory,
                                     UUID projectId) {}

    /**
     * @param titleSource where the title came from: PLACEHOLDER (still unnamed), AUTO (the first message),
     *                    MANUAL (a person). The console needs it to render an unnamed conversation
     *                    differently from one whose first message happened to be short, not to derive a name.
     */
    /**
     * @param modelId      the conversation's default model, or null for the CLI's own
     * @param thoughtLevel the conversation's default thinking effort in the provider's own vocabulary, or
     *                     null. It is never translated into low/medium/high: the console shows the
     *                     provider's label, so what it displays is what the CLI receives.
     */
    public record ConversationView(UUID conversationId, UUID projectId, String providerId, String title,
                                   String titleSource, String modelId, String thoughtLevel,
                                   String executionState, long executionRevision, Instant executionLockedAt,
                                   UUID executionLockedByRunId, boolean archived, Instant createdAt,
                                   Instant updatedAt, Instant lastUsedAt, Instant deletedAt,
                                   boolean awaitingReview) {
        static ConversationView of(ConversationRepository.Conversation conversation) {
            return new ConversationView(conversation.conversationId(), conversation.projectId(),
                conversation.providerId(), conversation.title(), conversation.titleSource(),
                conversation.modelId(), conversation.thoughtLevel(), conversation.executionState(),
                conversation.executionRevision(), conversation.executionLockedAt(),
                conversation.executionLockedByRunId(), conversation.archived(),
                conversation.createdAt(), conversation.updatedAt(), conversation.lastUsedAt(),
                conversation.deletedAt(), conversation.awaitingReview());
        }
    }

    /**
     * One message of the timeline.
     *
     * @param attachments always present, empty when the message carries none. Only a user message can carry
     *                    files: they are what was sent with that turn, in the order the user sent them.
     * @param segments    the answer split at its native message boundaries, oldest first; absent when the
     *                    stored body cannot be reproduced from this run's events (see {@link MessageSegment}).
     */
    public record MessageView(UUID messageId, UUID conversationId, UUID runId, String role, String body,
                              long ordinal, Long runRevision, Instant createdAt,
                              List<AttachmentView> attachments, List<MessageSegment> segments) {
        static MessageView of(MessageRepository.Message message) {
            return of(message, List.of(), List.of());
        }

        static MessageView of(MessageRepository.Message message, List<AttachmentView> attachments) {
            return of(message, attachments, List.of());
        }

        static MessageView of(MessageRepository.Message message, List<AttachmentView> attachments,
                              List<MessageSegment> segments) {
            return new MessageView(message.messageId(), message.conversationId(), message.runId(),
                message.role(), message.body(), message.ordinal(), message.runRevision(), message.createdAt(),
                attachments == null ? List.of() : List.copyOf(attachments),
                segments == null ? List.of() : List.copyOf(segments));
        }

        /**
         * One message with the files bound to its run.
         *
         * <p>The client identity of a file is the upload id, never the run-local {@code attachment_id};
         * a reference written before uploads existed has no upload id and therefore no id a client could
         * fetch, so it is left out instead of being rendered as an unreachable file. Every role but
         * {@code user} carries none — only a submit binds uploads.
         */
        static MessageView of(MessageRepository.Message message,
                              List<AttachmentRepository.Attachment> references,
                              Map<UUID, AttachmentUploadRepository.Upload> uploads,
                              List<MessageSegment> segments) {
            if (!MessageRepository.USER.equals(message.role()) || references == null || references.isEmpty())
                return of(message, List.of(), segments);
            var attachments = new ArrayList<AttachmentView>(references.size());
            for (var reference : references) {
                if (reference.uploadId() == null) continue;
                attachments.add(AttachmentView.of(uploads.get(reference.uploadId())));
            }
            return of(message, attachments, segments);
        }
    }

    /**
     * One stretch of an answer, split where the provider started a new native message.
     *
     * <p>Two different identities meet here and are deliberately named apart: {@code MessageView.messageId}
     * is the row's own UUID, while this segment's {@code messageId} is what the agent called the message.
     * They are never interchangeable, and neither is derived from the other.
     *
     * <p>{@code segmentId} is the key a client may use, and it is {@code "rev:" + firstRevision} for every
     * segment: unique inside the run by construction and independent of the provider's identifiers, which
     * may be absent, may be repeated by a later stretch of the same message, or may even spell a value a
     * suffix rule would collide with. {@code firstRevision} is the first <em>text</em> revision, so a
     * metadata statement never renames a stretch.
     *
     * <p>{@code firstRevision}/{@code lastRevision} are the run-event revisions this stretch covers, which is
     * what lets a reader tell which part of a run a saved message already contains: every event up to the
     * message's {@code runRevision} is represented by {@code body}, and nothing after it is. A metadata
     * revision (a phase stated at the end boundary) is inside the range but adds no text, so the range never
     * claims text it does not have.
     *
     * <p>The list is published only when joining its texts reproduces {@code body} exactly. A run stored
     * before this projection existed, or one whose visible text did not come from these events, keeps its
     * body and no segments — the reader falls back instead of being shown a second, shorter answer. That
     * fallback is what makes coverage two rules rather than one: with segments a reader keeps each native
     * message's deltas out of its draft up to that segment's own {@code lastRevision}, and with an empty
     * list the saved {@code body} covers the whole answer up to the message's {@code runRevision}. The
     * second rule is a revision bound, not a text comparison — an old body is never re-matched against
     * deltas by content.
     */
    public record MessageSegment(String segmentId, String messageId, String phase, String text,
                                 long firstRevision, long lastRevision) {
        static List<MessageSegment> of(List<RunEventRepository.TextSegment> segments) {
            if (segments == null || segments.isEmpty()) return List.of();
            var out = new ArrayList<MessageSegment>(segments.size());
            for (var segment : segments) {
                out.add(new MessageSegment(segment.segmentId(), segment.nativeMessageId(), segment.phase(),
                    segment.text(), segment.firstRevision(), segment.lastRevision()));
            }
            return List.copyOf(out);
        }
    }

    /**
     * One run as the console reads it. {@code state} is the stored five-value phase and {@code endReason}
     * the nine-value close vocabulary; neither is translated into a second status word here.
     */
    public record RunView(UUID runId, UUID projectId, UUID conversationId, long admissionSeq, String state,
                          RunEndReason endReason, String nativeOutcome, long revision, boolean outputComplete,
                          Instant startedAt, Instant stopRequestedAt, Instant stoppedAt, Instant endedAt) {
        static RunView of(TaskRunRepository.TaskRun run) {
            return new RunView(run.runId(), run.projectId(), run.conversationId(), run.admissionSeq(),
                run.state(), run.endReason(), run.nativeOutcome(), run.revision(), run.output().complete(),
                run.startedAt(), run.stopRequestedAt(), run.stoppedAt(), run.endedAt());
        }
    }

    public record DecisionView(UUID decisionId, UUID runId, String kind, String question, JsonNode options,
                               JsonNode questions, JsonNode answer, String deliveryState, Instant requestedAt,
                               Instant answeredAt) {
        static DecisionView of(DecisionRepository.Decision decision) {
            return new DecisionView(decision.decisionId(), decision.runId(), decision.kind(),
                decision.question(), decision.options(), decision.questions(), decision.answer(),
                decision.deliveryState(), decision.requestedAt(), decision.answeredAt());
        }
    }

    /**
     * How far a reader has read one run, so a reconnecting client resumes per run instead of guessing a
     * conversation-wide order the schema does not define (events are ordered by {@code run_id, revision}).
     */
    public record RunCursor(UUID runId, long revision) {}

    /**
     * Everything the conversation page needs in one read: parents, recent runs, the timeline, open
     * questions, and the bounded tail of closed ones.
     *
     * <p>{@code closedDecisions} is read-only history — what was answered and what the run's end expired —
     * so a page can show a question it can no longer answer without re-reading the whole conversation.
     */
    public record ConversationSnapshot(ConversationView conversation, ProjectView project, List<RunView> runs,
                                       List<MessageView> messages, List<DecisionView> decisions,
                                       List<DecisionView> closedDecisions, List<RunCursor> cursors) {}

    public record MessagePage(List<MessageView> messages, Long nextBefore) {}

    /**
     * One stored run event, shaped exactly as the stream sends it.
     *
     * <p>{@code revision} is the run-local cursor: it orders the events and doubles as the next request's
     * {@code after}. {@code payload} is the bounded projection the writer stored, never the provider's raw
     * frame.
     */
    public record RunEventFrame(UUID eventId, UUID runId, long revision, String type, Instant occurredAt,
                                JsonNode payload) {}

    /**
     * A bounded page of one run's events, with the facts a reader needs to walk it honestly.
     *
     * <p>{@code run} is carried because a run reached this way may be older than the snapshot's recent page:
     * a history entry has to be able to say what happened to the run it is expanding, and asking the
     * snapshot would answer nothing for a run the snapshot no longer lists. It is the same view the snapshot
     * uses, not a second status vocabulary.
     *
     * <p>{@code hasMore} and {@code complete} are the two answers a reader actually needs and neither is
     * inferred from the event types: {@code hasMore} is a store question (is anything committed after this
     * page), and {@code complete} additionally requires the run to be over.
     */
    public record RunEventPage(UUID conversationId, UUID runId, RunView run, long after, long nextAfter,
                               boolean hasMore, boolean complete, List<RunEventFrame> events) {}

    public record Providers(List<ProviderView> providers) {}

    /**
     * One selectable model or thinking level, exactly as the provider's receipt named it.
     *
     * @param thoughtLevels null when unobserved; an explicit empty model list confirms no effort support
     */
    public record CatalogEntry(String id, String label, String description, boolean isDefault,
                               @JsonInclude(JsonInclude.Include.NON_NULL) List<CatalogEntry> thoughtLevels) {
        public CatalogEntry(String id, String label, String description, boolean isDefault) {
            this(id, label, description, isDefault, List.of());
        }
    }

    /**
     * What a provider said it can run, or an explicit "never observed".
     *
     * <p>{@code observedAt} null means no observation has succeeded yet; the console then offers only the
     * CLI's default and says so, instead of presenting an invented list. {@code state} reports the discovery
     * itself, so "loading" and "failed" are not mistaken for "empty".
     */
    public record ProviderCatalogView(String providerId, String state, boolean stale, String error,
                                      String modelId, String cliVersion, String source, Instant observedAt,
                                      List<CatalogEntry> models, List<CatalogEntry> thoughtLevels,
                                      @JsonInclude(JsonInclude.Include.NON_NULL)
                                      ProviderCatalogDiagnosticsView diagnostics) {
        static ProviderCatalogView empty(String providerId) {
            return new ProviderCatalogView(providerId, "NOT_OBSERVED", false, null, null, null, null, null,
                List.of(), List.of(), null);
        }

        static ProviderCatalogView of(ProviderCatalogRepository.Catalog catalog) {
            return new ProviderCatalogView(catalog.providerId(), "READY", false, null, null,
                catalog.cliVersion(), catalog.source(), catalog.observedAt(),
                entries(catalog.body().path("models"), true), entries(catalog.body().path("thoughtLevels"), false),
                null);
        }

        /**
         * One discovery answer: the state is the discovery's, the lists are the last successful observation.
         *
         * @param body the stored catalog body, or null when nothing has been observed yet
         */
        public static ProviderCatalogView observed(String providerId, String state, boolean stale, String error,
                                                   String modelId, String cliVersion, String source,
                                                   Instant observedAt, JsonNode body) {
            return observed(providerId, state, stale, error, modelId, cliVersion, source, observedAt, body, null);
        }

        /**
         * The same answer with the structured diagnostics of the last probe, or null when that probe is
         * unknown (never run, or run by a previous process).
         *
         * <p>Diagnostics describe the <em>probe</em>, never the catalog: a failed probe may keep the last
         * successful list, and then {@code observedAt}/{@code stale} still describe that older list while
         * {@code diagnostics.checkedAt} describes the failed attempt. They are not interchangeable.
         */
        public static ProviderCatalogView observed(String providerId, String state, boolean stale, String error,
                                                   String modelId, String cliVersion, String source,
                                                   Instant observedAt, JsonNode body,
                                                   ProviderCatalogDiagnosticsView diagnostics) {
            return new ProviderCatalogView(providerId, state, stale, error, modelId, cliVersion, source,
                observedAt, entries(body == null ? null : body.path("models"), true),
                entries(body == null ? null : body.path("thoughtLevels"), false), diagnostics);
        }

        private static List<CatalogEntry> entries(JsonNode array, boolean models) {
            if (array == null || !array.isArray()) return List.of();
            var entries = new java.util.ArrayList<CatalogEntry>();
            for (JsonNode node : array) {
                String id = node.path("id").asString(null);
                // A thinking level may legitimately be the empty string: some dialects offer "provider
                // default" as a real, selectable token, and folding it away here would make the value the
                // receipt named unselectable. A model id must still be non-empty.
                if (id == null || (models && id.isBlank())) continue;
                String label = node.path("label").asString(null);
                String description = node.path("description").asString(null);
                entries.add(new CatalogEntry(id, label == null || label.isBlank() ? id : label, description,
                    node.path("default").asBoolean(false),
                    models && node.path("thoughtLevels").isArray()
                        ? entries(node.path("thoughtLevels"), false) : null));
            }
            return List.copyOf(entries);
        }
    }

    public record ProviderView(String providerId, String displayName, String protocol, String executable,
                               List<String> supportedApprovalModes,
                               @JsonInclude(JsonInclude.Include.NON_NULL)
                               Map<String, ProviderCapabilityView> capabilities,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String capabilityBaselineVersion) {}

    /**
     * One capability, as the adapter declared it under the named baseline.
     *
     * <p>{@code support} is one of {@code SUPPORTED}/{@code UNSUPPORTED}/{@code UNVERIFIED}. A capability
     * the map does not name is unknown, not absent: the console must not read a missing key as "not
     * supported". {@code detail} is a short de-identified explanation of the evidence scope.
     */
    public record ProviderCapabilityView(String support, @JsonInclude(JsonInclude.Include.NON_NULL) String detail) {}

    /**
     * Where the last probe got its facts, and what it actually touched.
     *
     * <p>Every field may be null, and null always means "this probe did not establish it" — never "the
     * default". {@code errorCode} is a stable machine code (the human sentence stays in the catalog's
     * {@code error}); {@code checkedAt} is when the probe ended, not when an account was verified;
     * {@code executablePath} is the program actually resolved and started, so a configured command name
     * is never presented as a found path; {@code cliVersionSource} says which fact produced the top-level
     * {@code cliVersion}. No field carries a credential, a plugin stack trace or a raw stderr line.
     */
    public record ProviderCatalogDiagnosticsView(String errorCode, Instant checkedAt, String executablePath,
                                                 String cliVersionSource, String runtimeUser, String configHome,
                                                 String profile, String persistenceRoot) {}

    /**
     * One uploaded file, as the contract names it.
     *
     * <p>The stored path, the actor and the binding are deliberately absent: the console addresses a file
     * by {@code attachmentId} only, so no response teaches a client a path it could later try to supply.
     */
    public record AttachmentView(UUID attachmentId, String fileName, String kind, String mime, long sizeBytes,
                                 String sha256, String status, Instant expiresAt) {
        public static AttachmentView of(dev.agentsmaster.persistence.AttachmentUploadRepository.Upload upload) {
            return new AttachmentView(upload.uploadId(), upload.fileName(), upload.kind(), upload.mime(),
                upload.sizeBytes(), upload.sha256(), upload.status(), upload.expiresAt());
        }
    }

    /**
     * The server-owned upload limits (production issue 3). The page copies none of these numbers; it
     * uploads against the answer it last read.
     */
    public record AttachmentPolicyView(int maxFilesPerMessage, long maxFileBytes, long maxMessageBytes,
                                       long maxImageBytes, long draftTtlSeconds, List<String> imageMimeTypes,
                                       List<String> fileExtensions) {
        public static AttachmentPolicyView of(dev.agentsmaster.web.attachments.AttachmentPolicy policy) {
            return new AttachmentPolicyView(policy.maxFilesPerMessage(), policy.maxFileBytes(),
                policy.maxMessageBytes(), policy.maxImageBytes(), policy.draftTtlSeconds(),
                policy.imageMimeTypes(), policy.fileExtensions());
        }
    }
}
