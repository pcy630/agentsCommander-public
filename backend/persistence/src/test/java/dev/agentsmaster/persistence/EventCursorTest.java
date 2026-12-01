package dev.agentsmaster.persistence;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class EventCursorTest {
    @Test void decimalCursorIsCheckedAtSigned64Boundary() {
        assertEquals(9007199254740993L, EventCursor.parse("9007199254740993"));
        assertEquals(Long.MAX_VALUE, EventCursor.parse("9223372036854775807"));
        for (String invalid : new String[]{"9223372036854775808", "9999999999999999999", "-1", "+1", "01", "", " 1"})
            assertThrows(RepositoryException.class, () -> EventCursor.parse(invalid));
    }
}
