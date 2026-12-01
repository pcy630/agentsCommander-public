package dev.agentsmaster.runtime.process;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LaunchSpecTest {
    private static final Duration STOP = Duration.ofSeconds(2);
    private static final Path CWD = Path.of("").toAbsolutePath();

    private static LaunchSpec spec(String executable, List<String> arguments, Path cwd, Duration stop) {
        return new LaunchSpec(executable, arguments, cwd, Map.of(), stop);
    }

    @Test void rejectsMissingExecutable() {
        assertThrows(IllegalArgumentException.class, () -> spec(null, List.of(), CWD, STOP));
        assertThrows(IllegalArgumentException.class, () -> spec("", List.of(), CWD, STOP));
        assertThrows(IllegalArgumentException.class, () -> spec("   ", List.of(), CWD, STOP));
    }

    @Test void rejectsCwdThatIsRelativeOrMissing() {
        assertThrows(IllegalArgumentException.class, () -> spec("ping", List.of(), Path.of("relative-dir"), STOP));
        assertThrows(IllegalArgumentException.class, () -> spec("ping", List.of(), CWD.resolve("does-not-exist"), STOP));
        assertThrows(NullPointerException.class, () -> spec("ping", List.of(), null, STOP));
    }

    @Test void acceptsAnExistingAbsoluteDirectory(@TempDir Path directory) {
        assertTrue(Files.isDirectory(directory));
        assertEquals(directory, spec("ping", List.of(), directory, STOP).workingDirectory());
    }

    @Test void rejectsNullElementsInsideArgv() {
        assertThrows(IllegalArgumentException.class, () -> spec("ping", Arrays.asList("-n", null), CWD, STOP));
        assertThrows(NullPointerException.class, () -> spec("ping", null, CWD, STOP));
    }

    @Test void rejectsStopTimeoutOutsideTheBoundedWindow() {
        assertThrows(IllegalArgumentException.class, () -> spec("ping", List.of(), CWD, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> spec("ping", List.of(), CWD, Duration.ofNanos(-1)));
        assertThrows(IllegalArgumentException.class,
            () -> spec("ping", List.of(), CWD, LaunchSpec.MAX_STOP_TIMEOUT.plusSeconds(1)));
        assertThrows(NullPointerException.class, () -> spec("ping", List.of(), CWD, null));
    }

    @Test void copiesArgumentsSoACallerCannotMutateThem() {
        var arguments = new java.util.ArrayList<>(List.of("a"));
        var created = spec("ping", arguments, CWD, STOP);
        arguments.add("b");
        assertEquals(List.of("a"), created.arguments());
        assertThrows(UnsupportedOperationException.class, () -> created.arguments().add("c"));
    }

    @Test void unitNameIsDerivedFromTheRunIdAndBounded() {
        assertEquals("agentsmaster-run-abc_1.2-3", ProcessSupervisor.unitName("abc_1.2-3"));
        assertThrows(IllegalArgumentException.class, () -> ProcessSupervisor.unitName(null));
        assertThrows(IllegalArgumentException.class, () -> ProcessSupervisor.unitName(""));
        assertThrows(IllegalArgumentException.class, () -> ProcessSupervisor.unitName("../../etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> ProcessSupervisor.unitName("has space"));
        assertThrows(IllegalArgumentException.class, () -> ProcessSupervisor.unitName("x".repeat(65)));
    }
}
