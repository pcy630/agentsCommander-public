package dev.agentsmaster.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * A second name for one directory, for the tests that are about that second name (DG05).
 *
 * <p>It is a junction on Windows and a symbolic link elsewhere, because those are the two aliases the
 * console has to survive. Creating either can be refused — a junction needs an NTFS volume, a symbolic
 * link needs a privilege the platform may not grant — so the outcome is optional: a caller must skip,
 * never assert, when the fixture it needs could not be built. A skipped alias test is not a passing one.
 */
public final class DirectoryAlias {
    private DirectoryAlias() {}

    /** @return the alias, or empty when this host refused to create one */
    public static Optional<Path> create(Path target, Path alias) {
        try {
            Files.deleteIfExists(alias);
            if (isWindows()) {
                Optional<Path> junction = junction(target, alias);
                if (junction.isPresent()) return junction;
            }
            Files.createSymbolicLink(alias, target);
            return Files.isSameFile(alias, target) ? Optional.of(alias) : Optional.empty();
        } catch (IOException | UnsupportedOperationException refused) {
            return Optional.empty();
        }
    }

    private static Optional<Path> junction(Path target, Path alias) {
        try {
            var process = new ProcessBuilder(
                List.of("cmd", "/c", "mklink", "/J", alias.toString(), target.toString()))
                .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            boolean settled = process.waitFor(30, TimeUnit.SECONDS);
            if (!settled || process.exitValue() != 0) return Optional.empty();
            return Files.isSameFile(alias, target) ? Optional.of(alias) : Optional.empty();
        } catch (IOException refused) {
            return Optional.empty();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows");
    }
}
