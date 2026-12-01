package dev.agentsmaster.web;

import dev.agentsmaster.persistence.release.SchemaReady;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** The single process must be able to answer a probe without a console session (T1.1 acceptance). */
class HealthControllerTest {
    @Test void healthReportsTheAcceptedSchemaAndTheEmbeddedExecutor() {
        var body = new HealthController(new SchemaReady(21)).health();
        assertEquals("ok", body.get("status"));
        assertEquals(21, body.get("schemaVersion"));
        assertEquals("embedded", body.get("execution"), "one process runs the execution side; a stale deploy must not read as split");
    }
}
