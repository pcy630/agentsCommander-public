package dev.agentsmaster.runner;

import dev.agentsmaster.persistence.archive.LegacyArchiveImporter;
import dev.agentsmaster.persistence.release.DatabaseConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Offline operator entrypoint for the legacy archive import (SOP T3.1).
 *
 * <p>It lives beside {@code --migrate} because it is the same kind of tool: a one-shot maintenance
 * action against a database descriptor, printing exactly one frozen line, refusing on stderr with a
 * non-zero exit. It is deliberately <em>not</em> an HTTP route: the console never runs this, and an
 * import must not be triggerable by whoever happens to be logged in.
 *
 * <pre>
 * java -jar runner-0.1.0-exec.jar --import-archive --bundle /srv/archive/bundle --db-config migration.properties
 * </pre>
 */
public final class ArchiveImportMaintenance {
    private static final Set<String> OPTIONS = Set.of("--bundle", "--db-config");
    private ArchiveImportMaintenance() {}

    public static void run(String[] args) {
        try { execute(args); }
        catch (Exception failure) {
            System.err.println("Archive import refused: " + describe(failure));
            System.exit(1);
        }
    }

    static void execute(String[] args) throws Exception {
        if (args.length < 1 || !"--import-archive".equals(args[0]))
            throw new IllegalArgumentException("Archive import requires --import-archive");
        Map<String, String> options = new LinkedHashMap<>();
        for (int index = 1; index < args.length; index += 2) {
            if (index + 1 >= args.length || !OPTIONS.contains(args[index]) || options.put(args[index], args[index + 1]) != null)
                throw new IllegalArgumentException("Invalid archive import argument: " + args[index]);
        }
        Path bundle = Path.of(required(options, "--bundle"));
        if (!Files.isDirectory(bundle)) throw new IllegalArgumentException("archive_bundle_missing " + bundle);
        DatabaseConfig config = DatabaseConfig.load(Path.of(required(options, "--db-config")));

        var report = new LegacyArchiveImporter(source(config)).importBundle(bundle);
        if (report.alreadyImported()) {
            System.out.println("ARCHIVE_IMPORT_SKIPPED import=" + report.importId()
                + " export=" + report.sourceExportId() + " reason=already-imported");
            return;
        }
        System.out.println("ARCHIVE_IMPORT_OK import=" + report.importId()
            + " export=" + report.sourceExportId()
            + " projects=" + count(report, "projects")
            + " conversations=" + count(report, "conversations")
            + " runs=" + count(report, "runs")
            + " messages=" + count(report, "messages")
            + " decisions=" + count(report, "decisions")
            + " attachments=" + count(report, "attachments")
            + " unmapped=" + report.unmapped().size());
        for (String entry : report.unmapped()) System.out.println("  unmapped " + entry);
    }

    private static int count(LegacyArchiveImporter.Report report, String entity) {
        return report.counts().getOrDefault(entity, 0);
    }

    private static DriverManagerDataSource source(DatabaseConfig config) {
        var source = new DriverManagerDataSource();
        source.setUrl(config.url());
        source.setUsername(config.user());
        source.setPassword(config.password());
        var properties = new Properties();
        properties.setProperty("currentSchema", config.schema());
        properties.setProperty("connectTimeout", "30");
        properties.setProperty("socketTimeout", "600");
        source.setConnectionProperties(properties);
        return source;
    }

    private static String required(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Invalid archive import argument: " + key);
        return value;
    }

    private static String describe(Exception failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }
}
