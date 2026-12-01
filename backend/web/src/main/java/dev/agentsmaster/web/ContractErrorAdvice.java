package dev.agentsmaster.web;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.persistence.workflow.authority.HostAuthorityFailure;
import dev.agentsmaster.web.legacy.GoneException;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * The one error shape every route answers with (design §12): {@code {code, message, retryable, runId?}}.
 *
 * <p>{@code retryable} is derived from the code instead of being chosen per endpoint, so the same failure
 * cannot be described as "try again" on one route and "give up" on another. {@code runId} is present only
 * when the failure is about one run; a null there means "not run-scoped", never "unknown run".
 */
@RestControllerAdvice
public final class ContractErrorAdvice {

    public record ErrorResponse(ErrorCode code, String message, boolean retryable, UUID runId) {}

    @ExceptionHandler(RepositoryException.class)
    public ResponseEntity<?> repository(RepositoryException error) { return responseFor(error); }

    /** The same contract body for a controller-local SSE error; it still needs an explicit JSON type. */
    public static ResponseEntity<?> responseFor(RepositoryException error) {
        if (error.code() == ErrorCode.CURSOR_EXPIRED)
            return ResponseEntity.status(410)
                .header("Link", "</api/conversations/{id}/events>; rel=\"snapshot\"")
                .body(java.util.Map.of("code", "CURSOR_EXPIRED", "message", "Cursor no longer retained",
                    "retryable", false, "snapshotRequired", true));
        return response(error.code(), error.runId(), error.code().name());
    }

    /**
     * A removed route answers 410 with the replacement in the body, not 404 and not a redirect: a 404
     * would read as "your resource is missing", a redirect would keep an unmaintained surface alive.
     */
    @ExceptionHandler(GoneException.class)
    public ResponseEntity<ErrorResponse> gone(GoneException error) {
        return ResponseEntity.status(410)
            .body(new ErrorResponse(ErrorCode.GONE, error.getMessage(), false, null));
    }

    @ExceptionHandler({MissingRequestHeaderException.class, MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<ErrorResponse> invalid(Exception error) { return response(ErrorCode.INVALID_REQUEST); }

    @ExceptionHandler({DataAccessException.class, CannotCreateTransactionException.class})
    public ResponseEntity<ErrorResponse> unavailable(Exception error) { return response(ErrorCode.RUNTIME_UNAVAILABLE); }

    /** The authority's two sealed failures are the only 401/503 split for a verified host session. */
    @ExceptionHandler(HostAuthorityFailure.AuthenticationFactFailure.class)
    public ResponseEntity<ErrorResponse> unauthenticated(HostAuthorityFailure.AuthenticationFactFailure error) {
        return response(ErrorCode.UNAUTHENTICATED);
    }

    @ExceptionHandler(HostAuthorityFailure.TransactionIntegrityFailure.class)
    public ResponseEntity<ErrorResponse> authorityUnavailable(HostAuthorityFailure.TransactionIntegrityFailure error) {
        return response(ErrorCode.RUNTIME_UNAVAILABLE);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> tooLarge(Exception error) { return response(ErrorCode.PAYLOAD_TOO_LARGE); }

    @ExceptionHandler({MissingServletRequestPartException.class, MultipartException.class})
    public ResponseEntity<ErrorResponse> malformedMultipart(Exception error) { return response(ErrorCode.INVALID_REQUEST); }

    private static ResponseEntity<ErrorResponse> response(ErrorCode code) { return response(code, null, code.name()); }

    private static ResponseEntity<ErrorResponse> response(ErrorCode code, UUID runId, String message) {
        return ResponseEntity.status(code.httpStatus()).body(new ErrorResponse(code, message, retryable(code), runId));
    }

    /**
     * The two codes that describe a momentary condition. Everything else is a statement about the request
     * or the resource, which retrying unchanged cannot fix.
     */
    private static boolean retryable(ErrorCode code) {
        return code == ErrorCode.RATE_LIMITED || code == ErrorCode.RUNTIME_UNAVAILABLE;
    }
}
