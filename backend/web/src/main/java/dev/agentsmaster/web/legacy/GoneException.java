package dev.agentsmaster.web.legacy;

/**
 * A route the API convergence removed (refactor card T2.1).
 *
 * <p>It answers 410 with a message that names the replacement, because the useful fact for a client is
 * "this endpoint moved to X". A 404 would read as "your resource is missing", and a redirect would let an
 * unmaintained surface keep working.
 */
public final class GoneException extends RuntimeException {

    private GoneException(String message) { super(message); }

    /** The route exists under another name; the message names it. */
    public static GoneException movedTo(String route) {
        if (route == null || route.isBlank()) throw new IllegalArgumentException("route is required");
        return new GoneException("This route is gone; use " + route + " instead");
    }

    /** The capability itself is retired and has no successor in this build. */
    public static GoneException retired(String reason) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason is required");
        return new GoneException("This route is retired: " + reason);
    }
}
