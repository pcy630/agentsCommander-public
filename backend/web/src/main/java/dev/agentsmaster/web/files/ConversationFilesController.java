package dev.agentsmaster.web.files;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Read-only files, independent of the project's Git state and of the task execution queue. */
@RestController
public final class ConversationFilesController {
    private final ProjectFilesService files;
    public ConversationFilesController(ProjectFilesService files) { this.files = files; }
    public record DownloadRequest(List<String> paths) {}

    @GetMapping("/api/conversations/{conversationId}/files")
    public ProjectFilesService.Listing list(@PathVariable("conversationId") UUID conversationId,
            @RequestParam(name = "path", defaultValue = "") String path,
            @RequestParam(name = "offset", defaultValue = "0") int offset,
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        return files.list(conversationId, path, offset, limit);
    }

    @PostMapping("/api/conversations/{conversationId}/files/download")
    public void download(@PathVariable("conversationId") UUID conversationId, @RequestBody DownloadRequest request,
            HttpServletResponse response) throws IOException {
        // Preparation finishes before the response starts: a missing or changing file is a JSON error.
        try (var prepared = files.prepare(conversationId, request.paths())) {
            response.setContentType(prepared.contentType());
            response.setContentLengthLong(prepared.length());
            response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + encoded(prepared.fileName()));
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Cache-Control", "no-store");
            Files.copy(prepared.file(), response.getOutputStream());
        }
    }

    @ExceptionHandler(ProjectFilesException.class)
    public ResponseEntity<Map<String, Object>> failure(ProjectFilesException error) {
        int status = switch (error.code()) {
            case INVALID_PATH, INVALID_SELECTION -> 400;
            case FILES_NOT_FOUND -> 404;
            case FILES_CHANGED -> 409;
            case DOWNLOAD_LIMIT_EXCEEDED -> 413;
            case FILES_UNAVAILABLE -> 503;
        };
        return ResponseEntity.status(status).body(Map.of("code", error.code().name(), "message", error.code().name(),
            "retryable", status == 409 || status == 503));
    }

    static String encoded(String name) {
        var result = new StringBuilder();
        for (byte value : name.getBytes(StandardCharsets.UTF_8)) {
            int b = value & 255;
            if (b >= 'a' && b <= 'z' || b >= 'A' && b <= 'Z' || b >= '0' && b <= '9' || "!#$&+-.^_`|~".indexOf(b) >= 0)
                result.append((char) b);
            else result.append('%').append(Character.toUpperCase(Character.forDigit(b >>> 4, 16)))
                .append(Character.toUpperCase(Character.forDigit(b & 15, 16)));
        }
        return result.toString();
    }
}
