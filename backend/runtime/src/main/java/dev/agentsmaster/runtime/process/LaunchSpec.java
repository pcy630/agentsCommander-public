package dev.agentsmaster.runtime.process;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Everything needed to start one run, with no interpretation of what the run does.
 *
 * <p>{@code executable} plus {@code arguments} are handed to the OS as an argv array and never joined
 * into a shell string, so a value containing spaces or quotes stays exactly one argument. The working
 * directory must already exist and be absolute: a mistyped path is a launch error, not a directory that
 * silently appears under the server's own cwd.
 */
public record LaunchSpec(String executable, List<String> arguments, Path workingDirectory,
                         Map<String, String> environment, Duration stopTimeout) {

    /** Upper bound so a stuck stop cannot block the caller forever. */
    public static final Duration MAX_STOP_TIMEOUT = Duration.ofSeconds(30);

    public LaunchSpec {
        if (executable == null || executable.isBlank())
            throw new IllegalArgumentException("executable is required");
        if (arguments == null) throw new NullPointerException("arguments");
        if (workingDirectory == null) throw new NullPointerException("workingDirectory");
        if (environment == null) throw new NullPointerException("environment");
        if (stopTimeout == null) throw new NullPointerException("stopTimeout");
        if (!workingDirectory.isAbsolute())
            throw new IllegalArgumentException("workingDirectory must be absolute: " + workingDirectory);
        if (!Files.isDirectory(workingDirectory))
            throw new IllegalArgumentException("workingDirectory must be an existing directory: " + workingDirectory);
        for (String argument : arguments)
            if (argument == null) throw new IllegalArgumentException("argument must not be null");
        if (stopTimeout.isZero() || stopTimeout.isNegative() || stopTimeout.compareTo(MAX_STOP_TIMEOUT) > 0)
            throw new IllegalArgumentException("stopTimeout must be within 0..30 seconds");
        arguments = List.copyOf(arguments);
        environment = Map.copyOf(environment);
    }
}
