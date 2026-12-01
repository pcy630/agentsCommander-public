package dev.agentsmaster.persistence;
import dev.agentsmaster.adapter_api.ErrorCode;
/** The schema's 19 digit shape alone does not guarantee a signed 64 bit cursor. */
public final class EventCursor {
    private EventCursor() {}
    public static long parse(String value) {
        if (value == null || !value.matches("0|[1-9][0-9]{0,18}")) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        try { return Long.parseLong(value); }
        catch (NumberFormatException overflow) { throw new RepositoryException(ErrorCode.INVALID_REQUEST); }
    }
}
