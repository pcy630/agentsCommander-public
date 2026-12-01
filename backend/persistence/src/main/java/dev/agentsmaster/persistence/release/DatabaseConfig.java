package dev.agentsmaster.persistence.release;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;

/** Private operator database descriptor. Exactly url/username/password/schema; never logs credentials. */
public record DatabaseConfig(String url, String user, String password, String schema) {
    private static final Set<String> KEYS = Set.of("url", "username", "password", "schema");
    public static DatabaseConfig load(Path path) {
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("db_config_missing");
        var properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path)) { properties.load(reader); }
        catch (IOException failure) { throw new IllegalArgumentException("db_config_unreadable"); }
        if (!properties.stringPropertyNames().equals(KEYS)) throw new IllegalArgumentException("db_config_keys_invalid");
        String url = required(properties, "url"), user = required(properties, "username"), password = required(properties, "password"), schema = required(properties, "schema");
        if (!schema.matches("[a-z][a-z0-9_]{0,62}")) throw new IllegalArgumentException("db_config_schema_invalid");
        return new DatabaseConfig(url, user, password, schema);
    }
    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("db_config_" + key + "_blank");
        return value.trim();
    }
    @Override public String toString() { return "DatabaseConfig[user=" + user + ", schema=" + schema + "]"; }
}
