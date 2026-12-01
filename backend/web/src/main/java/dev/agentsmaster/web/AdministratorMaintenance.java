package dev.agentsmaster.web;

import dev.agentsmaster.persistence.release.DatabaseConfig;
import java.io.Console;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;

/** One-time console administrator bootstrap; keeps the existing password/TOTP/recovery-code tables. */
public final class AdministratorMaintenance {
    record Options(UUID actor, Path keyFile, Path dbConfig, String command) {}

    private AdministratorMaintenance() {}

    static Options parse(String[] args) {
        if (args.length == 0 || !Set.of("--bootstrap-admin", "--issue-setup-code", "--recover-admin").contains(args[0])) {
            throw new IllegalArgumentException("Expected --bootstrap-admin, --issue-setup-code or --recover-admin");
        }
        boolean bootstrap = args[0].equals("--bootstrap-admin");
        Set<String> required = bootstrap ? Set.of("--actor", "--key-file", "--db-config") : Set.of("--key-file", "--db-config");
        var values = new HashMap<String, String>();
        for (int i = 1; i < args.length; i += 2) {
            if (i + 1 >= args.length) throw new IllegalArgumentException("Option requires a value: " + args[i]);
            if (!required.contains(args[i])) {
                throw new IllegalArgumentException("Unsupported bootstrap option: " + args[i]);
            }
            if (values.put(args[i], args[i + 1]) != null) throw new IllegalArgumentException("Duplicate bootstrap option: " + args[i]);
        }
        if (!values.keySet().equals(required)) {
            throw new IllegalArgumentException(bootstrap ? "--actor, --key-file and --db-config are required" : "--key-file and --db-config are required");
        }
        UUID actor = null;
        try {
            if (bootstrap) actor = UUID.fromString(values.get("--actor"));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Actor must be a UUID", invalid);
        }
        return new Options(actor, Path.of(values.get("--key-file")), Path.of(values.get("--db-config")), args[0]);
    }

    public static void run(String[] args) {
        Options options = parse(args);
        Console console = System.console();
        if (console == null) throw new IllegalStateException("Interactive local operator console required");
        if (!options.command().equals("--bootstrap-admin")) {
            runSetupCommand(options, console);
            return;
        }
        char[] password = console.readPassword("Console password (12+ characters): ");
        char[] confirmation = console.readPassword("Confirm console password: ");
        char[] seed = console.readPassword("Authenticator Base32 seed: ");
        try {
            if (!Arrays.equals(password, confirmation)) throw new IllegalArgumentException("Passwords do not match");
            DatabaseConfig config = DatabaseConfig.load(options.dbConfig());
            var source = new org.springframework.jdbc.datasource.DriverManagerDataSource();
            source.setUrl(config.url());
            source.setUsername(config.user());
            source.setPassword(config.password());
            var properties = new Properties();
            properties.setProperty("currentSchema", config.schema());
            source.setConnectionProperties(properties);
            var totp = new TotpService(options.keyFile(), Clock.systemUTC());
            var result = new AdministratorBootstrap(source, totp)
                    .create(options.actor(), password, new String(seed));
            console.printf("Administrator initialized. Store these one-time recovery codes privately:%n");
            for (String code : result.recoveryCodes()) console.printf("%s%n", code);
        } finally {
            Arrays.fill(password, '\0');
            Arrays.fill(confirmation, '\0');
            Arrays.fill(seed, '\0');
        }
    }

    private static void runSetupCommand(Options options, Console console) {
        DatabaseConfig config = DatabaseConfig.load(options.dbConfig());
        var source = new org.springframework.jdbc.datasource.DriverManagerDataSource();
        source.setUrl(config.url());source.setUsername(config.user());source.setPassword(config.password());
        var properties = new Properties();properties.setProperty("currentSchema", config.schema());source.setConnectionProperties(properties);
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(source);
        boolean exists = Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from console_administrator)", Boolean.class));
        Path key = AuthenticationKeyFile.ensure(options.keyFile(), exists);
        Clock clock = Clock.systemUTC();
        var service = new ConsoleSetupService(source, new TotpService(key, clock), new ConsoleSecretCipher(key), clock);
        if (options.command().equals("--issue-setup-code")) {
            String code = service.issueCode();
            console.printf("One-time setup code (expires in 15 minutes). Keep this private:%n%s%n", code);
            return;
        }
        if (!exists) throw new IllegalStateException("No administrator exists to recover");
        char[] password = console.readPassword("New console password (12+ characters): ");
        char[] confirmation = console.readPassword("Confirm new console password: ");
        char[] code = null;
        try {
            if (password == null || confirmation == null || !Arrays.equals(password, confirmation)) throw new IllegalArgumentException("Passwords do not match");
            String seed = ConsoleSetupService.newSeed();
            console.printf("Enroll the new authenticator privately. Manual seed:%n%s%nAuthenticator URI:%n%s%n", seed, ConsoleSetupService.otpauth(seed));
            code = console.readPassword("New authenticator code: ");
            if (code == null) throw new IllegalArgumentException("Authenticator confirmation required");
            var result = service.recover(password, seed, new String(code));
            console.printf("Administrator recovered; previous sessions and recovery codes are revoked. Store these new recovery codes privately:%n");
            for (String recovery : result.recoveryCodes()) console.printf("%s%n", recovery);
        } finally {
            if (password != null) Arrays.fill(password, '\0');
            if (confirmation != null) Arrays.fill(confirmation, '\0');
            if (code != null) Arrays.fill(code, '\0');
        }
    }
}
