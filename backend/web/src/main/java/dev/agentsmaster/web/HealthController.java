package dev.agentsmaster.web;

import dev.agentsmaster.persistence.release.SchemaReady;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Liveness for the deployment smoke test (refactor card T1.1 acceptance). It answers before login
 * because a probe cannot carry a console session, and it reports only facts the process already knows:
 * the schema version the gate accepted and that the execution side runs in this same process.
 */
@RestController
public class HealthController {
    private final SchemaReady schema;

    public HealthController(SchemaReady schema) { this.schema = schema; }

    @GetMapping("/api/health")
    public Map<String, Object> health() {
        var body = new LinkedHashMap<String, Object>();
        body.put("status", "ok");
        body.put("schemaVersion", schema.expectedVersion());
        body.put("execution", "embedded");
        return body;
    }
}
