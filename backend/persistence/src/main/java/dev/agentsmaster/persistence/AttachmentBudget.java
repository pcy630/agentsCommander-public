package dev.agentsmaster.persistence;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.AttachmentUploadRepository.Upload;
import java.util.List;

/**
 * What one message's files may add up to (design §5.5).
 *
 * <p>The upload endpoint already refuses a file over its own limit while streaming, but only the
 * admission transaction sees a whole message: eight files of 10 MiB each are eight legal uploads and one
 * impossible turn. The two totals here are the ones {@code /api/attachment-policy} advertises, read from
 * {@link RequestLimits}, so the console cannot promise a limit this code does not keep.
 *
 * <p>Images are bounded separately because their bytes travel inside the prompt frame: a 4 MiB total keeps
 * the base64 projection inside the transport's write budget, while eight text files of the same combined
 * size are simply read from disk by the agent.
 *
 * <p>Pure by design so the rule is testable without a database; the caller supplies the rows it already
 * locked, in the user's order.
 */
final class AttachmentBudget {

    private AttachmentBudget() {}

    /**
     * Refuses a message whose files exceed either total.
     *
     * @throws RepositoryException {@code ATTACHMENT_LIMIT_EXCEEDED} when the files are too many bytes in
     *                             total, or when the images alone are too many
     */
    static void check(List<Upload> files) {
        if (files == null || files.isEmpty()) return;
        long total = 0;
        long images = 0;
        for (Upload file : files) {
            total += file.sizeBytes();
            // The same token AttachmentPolicy uses for the kind, so a row written by any path is counted.
            if ("image".equals(file.kind())) images += file.sizeBytes();
        }
        if (total > RequestLimits.ATTACHMENT_BYTES_PER_MESSAGE
            || images > RequestLimits.ATTACHMENT_IMAGE_BYTES_PER_MESSAGE)
            throw new RepositoryException(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED);
    }
}
