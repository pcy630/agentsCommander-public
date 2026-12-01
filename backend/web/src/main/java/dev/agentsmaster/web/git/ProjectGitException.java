package dev.agentsmaster.web.git;

/**
 * The only failure mode the git surface has: something about the directory, the path or the process was
 * not usable. It is deliberately one type with a {@link Code} rather than four exceptions, because the
 * controller maps the code to an HTTP status and nothing above it needs to catch these separately.
 *
 * <p>{@link #getMessage()} is safe to show to a user: it never contains a raw command line.
 */
public final class ProjectGitException extends RuntimeException {

    /** Why the operation could not be answered; the controller turns one of these into a response. */
    public enum Code {
        /** The conversation has no project directory, the directory is gone, or it is not inside a repository. */
        NOT_A_REPOSITORY,
        /** git is missing, could not be started, or exited non-zero. */
        UNAVAILABLE,
        /** The path is not a relative path inside the work tree. */
        INVALID_PATH,
        /** git did not finish inside the deadline and was killed. */
        TIMEOUT
    }

    private final Code code;

    public ProjectGitException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public ProjectGitException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
