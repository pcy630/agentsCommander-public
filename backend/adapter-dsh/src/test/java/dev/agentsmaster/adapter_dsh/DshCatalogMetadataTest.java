package dev.agentsmaster.adapter_dsh;

import dev.agentsmaster.adapter_api.driver.AgentDriver;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.runtime.RuntimeIo;
import dev.agentsmaster.runtime.process.LaunchEntry;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.LocalProcessSupervisor;
import dev.agentsmaster.runtime.process.StopOutcome;
import dev.agentsmaster.runtime.provider.LaunchRequest;
import dev.agentsmaster.runtime.provider.Provider;
import dev.agentsmaster.runtime.provider.ProviderDescriptor;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The actual Provider seam; synthetic package contents do not establish DSH code authenticity. */
@Timeout(12)
class DshCatalogMetadataTest {
    @TempDir Path temporary;

    @Test void aLegacyProviderNeedsNoNewImplementationAndReportsNoMetadata() {
        Provider legacy = new Provider() {
            @Override public ProviderDescriptor descriptor() {
                return new ProviderDescriptor("legacy", "Legacy", "fake", "fake", List.of());
            }
            @Override public LaunchSpec launchSpec(LaunchRequest request) {
                throw new AssertionError("metadata default must not create another launch spec");
            }
            @Override public AgentDriver createDriver(RuntimeIo io, AgentSignalSink sink) {
                throw new AssertionError("metadata default must not open a driver");
            }
        };
        assertTrue(legacy.prepareCatalogMetadata(spec("legacy")).verify(null).isEmpty());
    }

    @Test void unsupportedEntriesAndMissingAcceptedFactsRemainUnknown() throws Exception {
        var provider = new DshProvider();
        for (String value : List.of("dsh", "relative/lib/bin.js", temporary.resolve("dsh.cmd").toString(),
                temporary.resolve("dsh.bat").toString(), temporary.resolve("dsh.ps1").toString(),
                temporary.resolve("dsh.sh").toString())) {
            assertTrue(provider.prepareCatalogMetadata(spec(value)).verify(null).isEmpty(), value);
        }
        var entry = packageEntry("synthetic non-executable contents");
        assertTrue(provider.prepareCatalogMetadata(spec(entry.toString())).verify(null).isEmpty(),
            "preparation alone must not expose a declared version");
    }

    @Test void aFrozenSpecUsesItsOwnActuallyAcceptedEntry() throws Exception {
        Path entry = executablePackage();
        var provider = new DshProvider();
        LaunchSpec frozen = spec(entry.toString());
        var prepared = provider.prepareCatalogMetadata(frozen);
        assertTrue(prepared.verify(null).isEmpty());
        var supervisor = new LocalProcessSupervisor();
        String id = "provider-metadata-" + UUID.randomUUID();
        assertTrue(supervisor.startedEntry(id).isEmpty());
        supervisor.launch(id, frozen);
        try {
            assertTrue(prepared.verify(supervisor.startedEntry("another-run").orElse(null)).isEmpty());
            var observed = prepared.verify(supervisor.startedEntry(id).orElseThrow()).orElseThrow();
            assertEquals("0.2.1-rc.5", observed.version());
            assertEquals(entry.toRealPath(), observed.entryPath());
            assertEquals(entry.toString(), frozen.executable(), "the original entry is not rewritten");
            awaitExit(supervisor, id);
            assertEquals(observed, prepared.verify(supervisor.startedEntry(id).orElseThrow()).orElseThrow());
        } finally {
            stopAndRelease(supervisor, id);
        }
        assertTrue(prepared.verify(supervisor.startedEntry(id).orElse(null)).isEmpty());
    }

    @Test void changedMetadataCannotReuseAPreparedProviderObservation() throws Exception {
        Path entry = executablePackage();
        var provider = new DshProvider();
        LaunchSpec frozen = spec(entry.toString());
        var prepared = provider.prepareCatalogMetadata(frozen);
        var supervisor = new LocalProcessSupervisor();
        String id = "provider-metadata-change-" + UUID.randomUUID();
        supervisor.launch(id, frozen);
        try {
            var accepted = supervisor.startedEntry(id).orElseThrow();
            assertEquals("0.2.1-rc.5", prepared.verify(accepted).orElseThrow().version());
            writeManifest("0.2.1-rc.6");
            assertTrue(prepared.verify(supervisor.startedEntry(id).orElseThrow()).isEmpty(),
                "verify must delegate to the prepared reader, not serve a cached version");
            awaitExit(supervisor, id);
        } finally {
            stopAndRelease(supervisor, id);
        }
    }

    private LaunchSpec spec(String executable) {
        return new LaunchSpec(executable, List.of(), temporary.toAbsolutePath(), Map.of(), Duration.ofSeconds(2));
    }

    private Path packageEntry(String contents) throws Exception {
        Path entry = temporary.resolve("lib/bin.js").toAbsolutePath();
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, contents);
        writeManifest("0.2.1-rc.5");
        return entry;
    }

    private void writeManifest(String version) throws Exception {
        Files.writeString(temporary.resolve("package.json"),
            "{\"name\":\"@deepseek-ai/dsh\",\"version\":\"" + version + "\",\"bin\":{\"dsh\":\"lib/bin.js\"}}");
    }

    private Path executablePackage() throws Exception {
        Path entry = packageEntry("synthetic fixture, replaced before launch");
        var attrs = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        assumeTrue(attrs.fileKey() != null, "positive provider binding requires filesystem identity");
        assumeTrue(Files.isExecutable(Path.of("/bin/true")), "synthetic executable requires POSIX /bin/true");
        Files.copy(Path.of("/bin/true"), entry, StandardCopyOption.REPLACE_EXISTING);
        Files.setPosixFilePermissions(entry, PosixFilePermissions.fromString("rwx------"));
        assertTrue(LaunchEntry.capture(entry.toString()).isPresent(), "available identity must actually capture");
        return entry;
    }

    private static void awaitExit(LocalProcessSupervisor supervisor, String id) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (supervisor.endFacts(id).exitCode() == null && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(0, supervisor.endFacts(id).exitCode(), "synthetic entry must actually exit normally");
    }

    private static void stopAndRelease(LocalProcessSupervisor supervisor, String id) {
        var outcome = supervisor.stop(id);
        if (outcome instanceof StopOutcome.Stopped) supervisor.release(id);
        assertInstanceOf(StopOutcome.Stopped.class, outcome);
    }
}
