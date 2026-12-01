package dev.agentsmaster.web;

import dev.agentsmaster.persistence.container.ContainerExecutionGate.LocalBinding;
import dev.agentsmaster.persistence.container.ContainerGateControl;
import dev.agentsmaster.persistence.container.JdbcContainerExecutionGate;
import dev.agentsmaster.persistence.release.DatabaseConfig;
import dev.agentsmaster.persistence.release.ReleaseSchemaGate;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Early one-shot control; never constructs Spring, startup, queue or DeploymentLock. */
public final class ContainerControlMaintenance {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_OUTPUT_BYTES = 2 * 1024 * 1024;
    private static final Set<String> COMMANDS = Set.of("challenge", "status", "accept", "maintenance-begin", "maintenance-snapshot");
    private ContainerControlMaintenance() {}
    record Options(String command, Path dbConfig, Path installConfig, String evidence,
                   String operation, String oldRegistration, long receiptAfter) {}

    static Options parse(String[] args) {
        if (args.length < 1 || args.length > 16) throw invalid("CONTROL_ARGUMENTS_INVALID");
        boolean initialize = args[0].equals("--container-install-init");
        int start = initialize ? 1 : 2;
        String command = initialize ? "install-init" : args.length > 1 ? args[1] : "";
        if (!initialize && (!args[0].equals("--container-control") || !COMMANDS.contains(command)))
            throw invalid("CONTROL_COMMAND_INVALID");
        var required = new HashSet<>(Set.of("--db-config", "--install-config"));
        if (command.equals("accept")) required.add("--evidence");
        if (command.startsWith("maintenance-")) { required.add("--operation"); required.add("--old-registration"); }
        var allowed = new HashSet<>(required);
        if (command.equals("status")) allowed.add("--receipt-after");
        var options = new HashMap<String, String>();
        for (int index = start; index < args.length; index += 2) {
            if (index + 1 >= args.length || !allowed.contains(args[index]) || options.put(args[index], args[index + 1]) != null)
                throw invalid("CONTROL_ARGUMENTS_INVALID");
        }
        if (!options.keySet().containsAll(required)) throw invalid("CONTROL_ARGUMENTS_REQUIRED");
        Path database = ContainerInstallation.absolute(Path.of(options.get("--db-config")));
        Path installation = ContainerInstallation.absolute(Path.of(options.get("--install-config")));
        for (String key : Set.of("--evidence", "--operation", "--old-registration"))
            if (options.containsKey(key) && !options.get(key).matches("[0-9a-f]{64}")) throw invalid("CONTROL_DIGEST_INVALID");
        long cursor = 0;
        if (options.containsKey("--receipt-after")) {
            String text = options.get("--receipt-after");
            if (!text.matches("0|[1-9][0-9]{0,18}")) throw invalid("CONTROL_RECEIPT_CURSOR_INVALID");
            try { cursor = Long.parseLong(text); } catch (NumberFormatException invalid) { throw invalid("CONTROL_RECEIPT_CURSOR_INVALID"); }
        }
        return new Options(command, database, installation, options.get("--evidence"), options.get("--operation"), options.get("--old-registration"), cursor);
    }

    static Object execute(Options options, ContainerGateControl control, Supplier<LocalBinding> live) {
        return switch (options.command()) {
            case "challenge" -> control.readChallenge(live.get());
            case "status" -> control.status(options.receiptAfter(), 100);
            case "accept" -> control.acceptEvidence(live.get(), options.evidence());
            case "maintenance-begin" -> control.beginMaintenance(options.operation(), options.oldRegistration());
            case "maintenance-snapshot" -> control.snapshotMaintenance(options.operation(), options.oldRegistration());
            default -> throw invalid("CONTROL_COMMAND_INVALID");
        };
    }

    static Object initialize(ContainerGateControl.Installation installation, ContainerGateControl control) {
        control.initialize(installation);
        return Map.of("identitySource", "INSTALLER", "installation", installation);
    }

    /** Schema/library logs go to stderr before any DB work; stdout contains exactly one bounded JSON. */
    public static int run(String[] args) {
        PrintStream output = System.out;
        byte[] response;
        int code;
        System.setOut(System.err);
        try {
            Options options = parse(args);
            ContainerInstallation.Config config = ContainerInstallation.load(options.installConfig());
            DatabaseConfig database = DatabaseConfig.load(options.dbConfig());
            DriverManagerDataSource source = dataSource(database);
            String formatFile=System.getenv("AGENTSMASTER_FORMAT_FILE");
            if(formatFile!=null && !formatFile.isBlank()) {
                if(!formatFile.matches("[a-z0-9][a-z0-9_-]{0,63}\\.properties"))
                    throw invalid("FORMAT_COMPOSE_CONFIG_NAME");
                var format=WorkflowFormatDataSourceConfiguration.checkedConfig(
                    WorkflowFormatDataSourceConfiguration.MOUNT.resolve(formatFile));
                if(!format.compose()) throw invalid("FORMAT_COMPOSE_CONFIG_REQUIRED");
                dev.agentsmaster.persistence.workflow.WorkflowFormatMaintenance.requireRuntimeDatabase(
                    new org.springframework.jdbc.core.JdbcTemplate(source),format);
            }
            ReleaseSchemaGate.verify(source, embeddedSchemaHead());
            var gate = new JdbcContainerExecutionGate(source, config.installation(), config.publicKey(), config.evidenceRoot());
            Object data;
            if (options.command().equals("install-init")) {
                data = initialize(config.installation(), gate);
            } else {
                data = execute(options, gate, () -> ContainerInstallation.attach(config));
            }
            ObjectNode result = JSON.createObjectNode().put("result", "OK").put("command", options.command());
            ObjectNode rendered = JSON.valueToTree(data);
            if (data instanceof ContainerGateControl.MaintenanceSnapshot snapshot)
                rendered.set("oldRegistration", JSON.readTree(snapshot.oldRegistration()));
            result.set("data", rendered);
            response = JSON.writeValueAsBytes(result);
            if (response.length > MAX_OUTPUT_BYTES) throw invalid("CONTROL_RESPONSE_TOO_LARGE");
            code = 0;
        } catch (Exception refusal) {
            // The gate's own messages are sentences ("fresh registration cannot bypass old environment
            // maintenance"). Collapsing them to CONTROL_UNAVAILABLE hid the one fact the operator
            // needed, so printable text is preserved and only flattened to a single bounded line.
            String reason = refusal.getMessage();
            if (reason != null) reason = reason.replaceAll("\\s+", " ").trim();
            if (reason == null || !reason.matches("[A-Za-z][A-Za-z0-9_ .:,;'()/<>-]{0,200}")) reason = "CONTROL_UNAVAILABLE";
            response = JSON.writeValueAsBytes(Map.of("result", "REFUSED", "reason", reason));
            code = 2;
        } finally {
            System.setOut(output);
        }
        output.write(response, 0, response.length); output.println(); output.flush();
        return code;
    }

    static DriverManagerDataSource dataSource(DatabaseConfig database) {
        var source = new DriverManagerDataSource(database.url(), database.user(), database.password());
        var properties = new Properties();
        properties.setProperty("currentSchema", database.schema());
        properties.setProperty("connectTimeout", "5"); properties.setProperty("socketTimeout", "10");
        properties.setProperty("options", "-c statement_timeout=5000 -c lock_timeout=3000 -c idle_in_transaction_session_timeout=5000");
        source.setConnectionProperties(properties);
        return source;
    }

    /** Read embedded migration names only; validation itself still checks the complete applied set/checksums. */
    static int embeddedSchemaHead() throws java.io.IOException {
        int highest = 0;
        for (var resource : new PathMatchingResourcePatternResolver().getResources("classpath*:db/migration/V*__*.sql")) {
            String name = resource.getFilename();
            if (name != null && name.matches("V[1-9][0-9]*__.+\\.sql"))
                highest = Math.max(highest, Integer.parseInt(name.substring(1, name.indexOf("__"))));
        }
        if (highest == 0) throw invalid("SCHEMA_RESOURCES_MISSING");
        return highest;
    }
    private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException(reason); }
}
