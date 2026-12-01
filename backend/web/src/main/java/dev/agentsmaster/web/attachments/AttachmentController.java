package dev.agentsmaster.web.attachments;

import dev.agentsmaster.persistence.RequestLimits;
import dev.agentsmaster.web.TrustedActor;
import dev.agentsmaster.web.api.ApiView;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * The attachment routes of the contract (production issue 3).
 *
 * <p>Two rules shape this class. The client never names a path: an upload returns an opaque id and every
 * other route resolves the file from that id. And no answer, header or log line carries the stored path
 * or the digest of the root — the view below has no such field, and the content route streams the file
 * the service already proved readable.
 *
 * <p>Authentication is the security filter's job; this class only reads the actor it installed. CSRF is
 * likewise the filter's decision (token equality); the controller checks that the header is present and
 * well-shaped, which is the same boundary check every other write route makes.
 */
@RestController
public final class AttachmentController {

    private final AttachmentService attachments;

    public AttachmentController(AttachmentService attachments) { this.attachments = attachments; }

    /** The numbers and the allowlist the page must use instead of its own copies. */
    @GetMapping("/api/attachment-policy")
    public ApiView.AttachmentPolicyView policy() {
        return ApiView.AttachmentPolicyView.of(AttachmentPolicy.standard());
    }

    /**
     * One request, one file. A new object answers 201; the same Idempotency-Key with the same bytes
     * answers 200 and the object it already made, so a retried upload after a lost response does not
     * leave a second draft behind. The same key with different bytes is a 409.
     */
    @PostMapping("/api/conversations/{conversationId}/attachments")
    public ResponseEntity<ApiView.AttachmentView> upload(HttpServletRequest http,
                                                         @PathVariable("conversationId") UUID conversationId,
                                                         @RequestHeader("X-CSRF-Token") String csrf,
                                                         @RequestHeader("Idempotency-Key") String key,
                                                         @RequestParam("file") MultipartFile file) {
        UUID actor = TrustedActor.actor(http);
        RequestLimits.text(csrf, 512);
        RequestLimits.key(key);
        var stored = attachments.upload(actor, conversationId, key, file);
        return ResponseEntity.status(stored.replay() ? HttpStatus.OK : HttpStatus.CREATED)
            .body(ApiView.AttachmentView.of(stored.upload()));
    }

    @GetMapping("/api/conversations/{conversationId}/attachments/{attachmentId}")
    public ApiView.AttachmentView read(HttpServletRequest http,
                                       @PathVariable("conversationId") UUID conversationId,
                                       @PathVariable("attachmentId") UUID attachmentId) {
        return ApiView.AttachmentView.of(attachments.read(TrustedActor.actor(http), conversationId, attachmentId));
    }

    /**
     * Withdraws an unbound draft. 204 is also the answer for an already deleted draft, so the retry of a
     * lost response is not an error; a bound attachment is history and answers 409.
     */
    @DeleteMapping("/api/conversations/{conversationId}/attachments/{attachmentId}")
    public ResponseEntity<Void> delete(HttpServletRequest http,
                                       @PathVariable("conversationId") UUID conversationId,
                                       @PathVariable("attachmentId") UUID attachmentId,
                                       @RequestHeader("X-CSRF-Token") String csrf) {
        UUID actor = TrustedActor.actor(http);
        RequestLimits.text(csrf, 512);
        attachments.delete(actor, conversationId, attachmentId);
        return ResponseEntity.noContent().build();
    }

    /**
     * The authenticated bytes. An image keeps its own media type and renders inline; everything else is
     * an opaque download with an RFC 5987 name, because a text or HTML file must never be interpreted in
     * the console's origin. {@code nosniff} is repeated here so the rule holds even if a proxy strips the
     * filter's headers.
     */
    @GetMapping("/api/conversations/{conversationId}/attachments/{attachmentId}/content")
    public ResponseEntity<Resource> content(HttpServletRequest http,
                                            @PathVariable("conversationId") UUID conversationId,
                                            @PathVariable("attachmentId") UUID attachmentId) {
        var content = attachments.openContent(TrustedActor.actor(http), conversationId, attachmentId);
        var upload = content.upload();
        boolean image = "image".equals(upload.kind());
        var headers = new HttpHeaders();
        headers.setContentType(image ? MediaType.parseMediaType(upload.mime()) : MediaType.APPLICATION_OCTET_STREAM);
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
            image ? "inline" : "attachment; filename*=UTF-8''" + rfc5987(upload.fileName()));
        headers.set("X-Content-Type-Options", "nosniff");
        return new ResponseEntity<>(new FileSystemResource(content.file()), headers, HttpStatus.OK);
    }

    /**
     * The {@code ext-value} of RFC 5987: UTF-8 bytes, percent-encoded except for the characters the
     * grammar allows literally. The stored name is arbitrary Unicode, so quoting it in
     * {@code filename=} would let a quote or a newline break the header.
     */
    static String rfc5987(String name) {
        var encoded = new StringBuilder(name.length() + 16);
        for (byte value : name.getBytes(StandardCharsets.UTF_8)) {
            int unsigned = value & 0xFF;
            if ((unsigned >= 'a' && unsigned <= 'z') || (unsigned >= 'A' && unsigned <= 'Z')
                || (unsigned >= '0' && unsigned <= '9') || "!#$&+-.^_`|~".indexOf(unsigned) >= 0) {
                encoded.append((char) unsigned);
            } else {
                encoded.append('%')
                    .append(Character.toUpperCase(Character.forDigit(unsigned >>> 4, 16)))
                    .append(Character.toUpperCase(Character.forDigit(unsigned & 0x0F, 16)));
            }
        }
        return encoded.toString();
    }
}
