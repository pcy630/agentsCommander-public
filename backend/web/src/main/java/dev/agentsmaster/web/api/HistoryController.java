package dev.agentsmaster.web.api;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.AttachmentRepository;
import dev.agentsmaster.persistence.AttachmentUploadRepository;
import dev.agentsmaster.persistence.ConversationRepository;
import dev.agentsmaster.persistence.MessageRepository;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.RunEventRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.*;

/**
 * The read-only history of one conversation: the same rows the timeline shows, paged backwards.
 *
 * <p>It replaces the search endpoint and the event-history export with one thing a user actually asked
 * for — "show me what was said" — and it reads the message table only, so it works for a conversation
 * whose runs are long gone. {@code nextBefore} is the ordinal to pass back for the previous page; a null
 * means the beginning was reached.
 *
 * <p>Each user message carries the files that were sent with it, resolved from the run's own references:
 * the client-facing id is the upload id, and the stored path never leaves the server.
 *
 * <p>An agent message also carries the segments its saved body was folded from, when this run's events still
 * reproduce that body exactly. The page is otherwise unchanged: a body this server cannot re-derive keeps no
 * segments and is rendered as stored.
 */
@RestController
public final class HistoryController {

    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final AttachmentRepository attachmentReferences;
    private final AttachmentUploadRepository attachmentUploads;
    private final RunEventRepository events;

    public HistoryController(ConversationRepository conversations, MessageRepository messages,
                             AttachmentRepository attachmentReferences,
                             AttachmentUploadRepository attachmentUploads, RunEventRepository events) {
        this.conversations = conversations;
        this.messages = messages;
        this.attachmentReferences = attachmentReferences;
        this.attachmentUploads = attachmentUploads;
        this.events = events;
    }

    @GetMapping("/api/conversations/{conversationId}/history")
    public ApiView.MessagePage history(@PathVariable("conversationId") UUID conversationId,
                                       @RequestParam(value = "before", required = false) Long before,
                                       @RequestParam(value = "limit", defaultValue = "50") int limit) {
        conversations.find(conversationId).orElseThrow(() -> new RepositoryException(ErrorCode.NOT_FOUND));
        List<MessageRepository.Message> page = messages.page(conversationId, before, limit);
        Long nextBefore = page.size() < limit ? null : page.getLast().ordinal();
        var references = attachmentReferences.listByRuns(
            page.stream().map(MessageRepository.Message::runId).toList());
        Map<UUID, AttachmentUploadRepository.Upload> uploads = attachmentUploads.listByIds(
                references.values().stream().flatMap(List::stream)
                    .map(AttachmentRepository.Attachment::uploadId).toList())
            .stream().collect(Collectors.toMap(AttachmentUploadRepository.Upload::uploadId, upload -> upload));
        var segmentsByRun = events.segmentsByRun(page.stream()
            .filter(message -> MessageRepository.AGENT.equals(message.role()))
            .map(MessageRepository.Message::runId).toList());
        return new ApiView.MessagePage(page.stream()
            .map(message -> ApiView.MessageView.of(message, references.get(message.runId()), uploads,
                segments(message, segmentsByRun)))
            .toList(), nextBefore);
    }

    /**
     * The segments to publish for one stored message, or none when they would not reproduce its body.
     *
     * <p>Same rule as the snapshot: publishing a shorter answer built from today's events over a body that
     * was stored under different rules would silently lose text, so a mismatch falls back to the body.
     */
    private static List<ApiView.MessageSegment> segments(MessageRepository.Message message,
            Map<UUID, List<RunEventRepository.TextSegment>> segmentsByRun) {
        if (!MessageRepository.AGENT.equals(message.role()) || message.runId() == null) return List.of();
        var segments = ApiView.MessageSegment.of(segmentsByRun.get(message.runId()));
        if (segments.isEmpty()) return List.of();
        String joined = segments.stream().map(ApiView.MessageSegment::text).collect(Collectors.joining());
        return joined.equals(message.body()) ? segments : List.of();
    }
}
