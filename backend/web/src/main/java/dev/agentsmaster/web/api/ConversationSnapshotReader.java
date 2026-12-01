package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.MessageRepository;
import dev.agentsmaster.persistence.ProjectRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.TaskRunRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The conversation snapshot as one consistent read (design §6.4).
 *
 * <p>Three reads decide what the page shows — the runs, the timeline and the open questions — and a
 * reader that sees them at three different instants can render an answer whose run has already ended but
 * whose question is still open. They are therefore read inside one read-only {@code REPEATABLE_READ}
 * transaction, so the snapshot is a moment, not a smear.
 *
 * <p>The run page is "the recent 20 plus every started run that has not ended": a conversation with a
 * long queue would otherwise replace the run that is producing output with successors that have not
 * started. The two sets are merged by {@code runId} and ordered by admission, newest first, so the page
 * keeps one meaning — the newest run first — regardless of how many rows it took to fill it.
 *
 * <p>Questions are read as two sets for the same reason: the open ones the user can still answer, and a
 * bounded tail of the closed ones the page shows as history. Both are projections of the same stored row
 * and neither writes: reading a closed question never re-delivers it.
 */
public final class ConversationSnapshotReader {

    /** How many recent runs the page carries whatever their state; the active ones are added on top. */
    static final int RECENT_RUNS = 20;

    /**
     * How many closed questions the page carries. History is a window, not a second timeline: a long
     * conversation answers with its newest fifty and the read stays bounded.
     */
    static final int CLOSED_DECISIONS = 50;

    private final ConversationRepository conversations;
    private final ProjectRepository projects;
    private final TaskRunRepository runs;
    private final MessageRepository messages;
    private final DecisionRepository decisions;
    private final AttachmentRepository attachmentReferences;
    private final AttachmentUploadRepository attachmentUploads;
    private final dev.agentsmaster.persistence.RunEventRepository events;
    private final TransactionTemplate read;

    public ConversationSnapshotReader(ConversationRepository conversations, ProjectRepository projects,
                                      TaskRunRepository runs, MessageRepository messages,
                                      DecisionRepository decisions,
                                      AttachmentRepository attachmentReferences,
                                      AttachmentUploadRepository attachmentUploads,
                                      dev.agentsmaster.persistence.RunEventRepository events,
                                      PlatformTransactionManager transactions) {
        this.conversations = conversations;
        this.projects = projects;
        this.runs = runs;
        this.messages = messages;
        this.decisions = decisions;
        this.attachmentReferences = attachmentReferences;
        this.attachmentUploads = attachmentUploads;
        this.events = events;
        this.read = new TransactionTemplate(transactions);
        this.read.setReadOnly(true);
        this.read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public ApiView.ConversationSnapshot read(UUID conversationId, int limit) {
        return read.execute(status -> project(conversationId, limit));
    }

    private ApiView.ConversationSnapshot project(UUID conversationId, int limit) {
        var conversation = conversations.find(conversationId)
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        var project = projects.find(conversation.projectId())
            .orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));

        List<TaskRunRepository.TaskRun> page = runPage(conversationId);
        List<MessageRepository.Message> stored = messages.page(conversationId, null, limit);
        var references = attachmentReferences.listByRuns(
            stored.stream().map(MessageRepository.Message::runId).toList());
        var uploads = uploadsById(references);
        var segmentsByRun = segmentsByRun(stored);
        List<ApiView.MessageView> timeline = new ArrayList<>(stored.stream()
            .map(message -> ApiView.MessageView.of(message, references.get(message.runId()), uploads,
                segments(message, segmentsByRun))).toList());
        java.util.Collections.reverse(timeline);

        return new ApiView.ConversationSnapshot(ApiView.ConversationView.of(conversation),
            ApiView.ProjectView.of(project),
            page.stream().map(ApiView.RunView::of).toList(),
            timeline,
            decisions.listOpenByConversation(conversationId).stream().map(ApiView.DecisionView::of).toList(),
            decisions.listClosedByConversation(conversationId, CLOSED_DECISIONS).stream()
                .map(ApiView.DecisionView::of).toList(),
            page.stream().map(run -> new ApiView.RunCursor(run.runId(), run.revision())).toList());
    }

    /**
     * The segments of each agent message in the page, in one query for the whole page.
     *
     * <p>Only agent messages have an answer to split, and only a message bound to a run has events to read
     * it from. User and system messages therefore issue no query at all.
     */
    private Map<UUID, List<dev.agentsmaster.persistence.RunEventRepository.TextSegment>> segmentsByRun(
            List<MessageRepository.Message> stored) {
        return events.segmentsByRun(stored.stream()
            .filter(message -> MessageRepository.AGENT.equals(message.role()))
            .map(MessageRepository.Message::runId).toList());
    }

    /**
     * The segments to publish for one stored message, or none when they would not reproduce its body.
     *
     * <p>The equality is the whole compatibility story: a body written under different rules (a legacy
     * import, a run whose visible text did not come from these events, a run stored before this projection
     * existed) must keep its own body and no segments, so the page falls back to what was saved instead of
     * rendering a shorter answer built from today's events.
     */
    private static List<ApiView.MessageSegment> segments(MessageRepository.Message message,
            Map<UUID, List<dev.agentsmaster.persistence.RunEventRepository.TextSegment>> segmentsByRun) {
        if (!MessageRepository.AGENT.equals(message.role()) || message.runId() == null) return List.of();
        var segments = ApiView.MessageSegment.of(segmentsByRun.get(message.runId()));
        if (segments.isEmpty()) return List.of();
        String joined = segments.stream().map(ApiView.MessageSegment::text)
            .collect(Collectors.joining());
        return joined.equals(message.body()) ? segments : List.of();
    }

    /**
     * The upload row behind every run reference, read in one query for the whole page.
     *
     * <p>The reference row already carries the display facts, but the view states the upload's own status
     * and draft deadline, so those two are read from the row the client actually addresses. Inside the
     * snapshot's read transaction this is the same moment as the timeline, not a second snapshot.
     */
    private Map<UUID, AttachmentUploadRepository.Upload> uploadsById(
            Map<UUID, List<AttachmentRepository.Attachment>> references) {
        return attachmentUploads.listByIds(references.values().stream().flatMap(List::stream)
                .map(AttachmentRepository.Attachment::uploadId).toList())
            .stream().collect(Collectors.toMap(AttachmentUploadRepository.Upload::uploadId, upload -> upload));
    }

    /**
     * Recent rows first, then every started run that is still going, deduplicated by identity and
     * ordered by admission sequence. A started run that is also recent keeps its own row, not a copy.
     */
    private List<TaskRunRepository.TaskRun> runPage(UUID conversationId) {
        Map<UUID, TaskRunRepository.TaskRun> byId = new LinkedHashMap<>();
        for (var run : runs.listByConversation(conversationId, RECENT_RUNS)) byId.put(run.runId(), run);
        for (var run : runs.listStartedUnendedByConversation(conversationId)) byId.putIfAbsent(run.runId(), run);
        List<TaskRunRepository.TaskRun> page = new ArrayList<>(byId.values());
        page.sort((left, right) -> Long.compare(right.admissionSeq(), left.admissionSeq()));
        return page;
    }
}
