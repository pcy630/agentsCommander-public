package dev.agentsmaster.web.files;

/** Public file errors contain a code, never a host path or a filesystem exception message. */
public final class ProjectFilesException extends RuntimeException {
    public enum Code {
        INVALID_PATH, INVALID_SELECTION, FILES_NOT_FOUND, FILES_CHANGED,
        DOWNLOAD_LIMIT_EXCEEDED, FILES_UNAVAILABLE
    }
    private final Code code;
    public ProjectFilesException(Code code) { super(code.name()); this.code = code; }
    public ProjectFilesException(Code code, Throwable cause) { super(code.name(), cause); this.code = code; }
    public Code code() { return code; }
}
