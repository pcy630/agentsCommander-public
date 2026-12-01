package dev.agentsmaster.adapter_dsh;

import dev.agentsmaster.runtime.process.LaunchEntry;
import dev.agentsmaster.runtime.process.LaunchSpec;
import dev.agentsmaster.runtime.process.LocalProcessSupervisor;
import dev.agentsmaster.runtime.process.StopOutcome;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Real filesystem/reader consumers; one actual Local launch, never a DSH CLI or model request. */
@Timeout(12)
class DshPackageMetadataTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String VERSION = "0.2.1-rc.5";
    private static final String MARKER = "SYNTHETIC_PRIVATE_PACKAGE_METADATA";
    @TempDir Path temporary;
    private int sequence;

    @Test void aPackageDeclarationIsVerifiedAgainstAnActuallyAcceptedRun() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        Path executable = Path.of("/bin/true");
        assumeTrue(Files.isExecutable(executable), "this synthetic executable fixture requires POSIX /bin/true");
        // Deliberately synthetic package contents: this proves a declaration/entry binding, not DSH code authenticity.
        Files.copy(executable, fixture.entry(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.setPosixFilePermissions(fixture.entry(), PosixFilePermissions.fromString("rwx------"));
        var prepared = DshPackageMetadata.prepare(fixture.entry().toString()).orElseThrow();
        var supervisor = new LocalProcessSupervisor();
        String id = "metadata-actual-local";
        assertTrue(supervisor.startedEntry(id).isEmpty());
        supervisor.launch(id, new LaunchSpec(fixture.entry().toString(), List.of(), fixture.root(), Map.of(), Duration.ofSeconds(2)));
        try {
            var accepted = supervisor.startedEntry(id).orElseThrow();
            var observed = prepared.verify(accepted).orElseThrow();
            assertEquals(VERSION, observed.version());
            assertEquals(fixture.entry().toRealPath(), observed.entryPath());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            while (supervisor.endFacts(id).exitCode() == null && System.nanoTime() < deadline) Thread.sleep(10);
            assertEquals(0, supervisor.endFacts(id).exitCode(), "the fixture must actually exit normally");
            assertEquals(observed, prepared.verify(supervisor.startedEntry(id).orElseThrow()).orElseThrow());
        } finally {
            assertInstanceOf(StopOutcome.Stopped.class, supervisor.stop(id));
            supervisor.release(id);
        }
        assertTrue(supervisor.startedEntry(id).isEmpty());
    }

    @Test void validVersionsKeepTheirDeclarationAndDoNotExposeOtherMetadata() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        for (String version : List.of("0.0.0", VERSION, "1.2.3-alpha.1+build.007", "12.34.56-rc.0")) {
            var document = declaration(version);
            document.put("description", MARKER);
            document.putObject("env").put("TOKEN", MARKER);
            Files.writeString(fixture.manifest(), document.toString());
            var observed = DshPackageMetadata.prepare(fixture.entry().toString()).orElseThrow()
                .verify(identity(fixture.entry())).orElseThrow();
            assertEquals(version, observed.version());
            assertEquals(fixture.entry().toRealPath(), observed.entryPath());
            assertFalse(observed.toString().contains(MARKER));
        }
        assertEquals(List.of("version", "entryPath"), Arrays.stream(DshPackageMetadata.Observed.class.getRecordComponents())
            .map(component -> component.getName()).toList());
    }

    @Test void wrongNamesAndBinDeclarationsDoNotBorrowThePackage() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        for (String name : List.of("@deepseek-ai/dsh-extra", "dsh", "@DeepSeek-ai/dsh", "")) {
            var document = declaration(VERSION).put("name", name);
            reject(fixture, document.toString());
        }
        reject(fixture, declaration(VERSION).putNull("name").toString());
        reject(fixture, declaration(VERSION).put("name", 1).toString());
        for (String bin : List.of("lib/other.js", "../outside.js", "/bin/true", "C:\\bin\\dsh.js", "", "lib/bin.js/../outside.js")) {
            var document = declaration(VERSION);
            document.putObject("bin").put("dsh", bin);
            reject(fixture, document.toString());
        }
        reject(fixture, declaration(VERSION).put("bin", "lib/bin.js").toString());
        var wrongType = declaration(VERSION);
        wrongType.putObject("bin").put("dsh", 42);
        reject(fixture, wrongType.toString());
    }

    @Test void invalidVersionsRemainUnknownWithoutSubstringOrWhitespaceRepair() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        for (String version : List.of("", "v0.2.1", " 0.2.1", "0.2.1 ", "1.2", "1.2.3.4", "01.2.3", "1.02.3",
                "1.2.03", "1.2.3-01", "1.2.3-a..b", "1.2.3+", "1.2.3\n", "1.2.3-\u4e2d", "1.2.3-" + "a".repeat(128)))
            reject(fixture, declaration(version).toString());
        reject(fixture, declaration(VERSION).put("version", 123).toString());
        reject(fixture, declaration(VERSION).putNull("version").toString());
    }

    @Test void missingMalformedDuplicateDeepAndOversizedManifestsAreUnknown() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        Files.delete(fixture.manifest());
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isEmpty());
        for (String bad : List.of("{", "[]", "{}", declaration(VERSION) + " {}",
                "{\"name\":\"@deepseek-ai/dsh\",\"version\":\"0.2.1\",\"version\":\"9.9.9\",\"bin\":{\"dsh\":\"lib/bin.js\"}}",
                "{\"name\":\"other\",\"name\":\"@deepseek-ai/dsh\",\"version\":\"0.2.1\",\"bin\":{\"dsh\":\"lib/bin.js\"}}"))
            reject(fixture, bad);
        String valid = declaration(VERSION).toString();
        reject(fixture, valid.substring(0, valid.length() - 1) + ",\"deep\":" + "[".repeat(30) + "0" + "]".repeat(30) + "}");
        reject(fixture, declaration(VERSION).put("description", "x".repeat(65536)).toString());
        // The bound counts bytes, including trailing JSON whitespace, and accepts exactly 64 KiB.
        Files.writeString(fixture.manifest(), valid + " ".repeat(65536 - valid.length()));
        assertEquals(65536, Files.size(fixture.manifest()));
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isPresent());
        Files.writeString(fixture.manifest(), valid + " ".repeat(65537 - valid.length()));
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isEmpty());
    }

    @Test void metadataChangesCannotBorrowThePreparedVersion() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        var prepared = DshPackageMetadata.prepare(fixture.entry().toString()).orElseThrow();
        var accepted = identity(fixture.entry());
        Files.writeString(fixture.manifest(), declaration("9.9.9").toString());
        assertTrue(prepared.verify(accepted).isEmpty());
        Files.writeString(fixture.manifest(), declaration(VERSION).put("description", MARKER).toString());
        assertTrue(prepared.verify(accepted).isEmpty(), "even unexposed metadata bytes must retain the prepared digest");
        Files.delete(fixture.manifest());
        assertTrue(prepared.verify(accepted).isEmpty());
        assertTrue(prepared.verify(null).isEmpty());
    }

    @Test void changedOrDifferentEntriesCannotUseAPreparedDeclaration() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        var prepared = DshPackageMetadata.prepare(fixture.entry().toString()).orElseThrow();
        var original = identity(fixture.entry());
        var other = fixture();
        assertTrue(prepared.verify(identity(other.entry())).isEmpty());
        Files.writeString(fixture.entry(), "changed synthetic entry\n");
        assertTrue(prepared.verify(original).isEmpty());
        assertTrue(prepared.verify(identity(fixture.entry())).isEmpty());
        Files.delete(fixture.entry());
        assertTrue(prepared.verify(original).isEmpty());
    }

    @Test void aSameContentReplacementDoesNotPreserveTheEntryIdentity() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        var prepared = DshPackageMetadata.prepare(fixture.entry().toString()).orElseThrow();
        var original = identity(fixture.entry());
        byte[] bytes = Files.readAllBytes(fixture.entry());
        Files.move(fixture.entry(), fixture.root().resolve("old-entry.js"));
        Files.write(fixture.entry(), bytes);
        assertTrue(prepared.verify(original).isEmpty());
        assertTrue(prepared.verify(identity(fixture.entry())).isEmpty());
    }

    @Test void theNearestManifestAndRealPackageRootAreBoundaries() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        Path nearer = fixture.entry().getParent().resolve("package.json");
        Files.writeString(nearer, "{\"name\":\"unrelated-inner-package\"}");
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isEmpty());
        Files.delete(nearer);
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isPresent());
        Files.createDirectory(nearer);
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isEmpty());
        Files.delete(nearer);
        Path outside = temporary.resolve("external-manifest.json");
        Files.move(fixture.manifest(), outside);
        Files.createSymbolicLink(fixture.manifest(), outside);
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isEmpty());
    }

    @Test void aRealLinkCanIdentifyTheEntryButRetargetingCannotBorrowIt() throws Exception {
        var fixture = fixture();
        requireIdentity(fixture.entry());
        Path link = temporary.resolve("dsh");
        Files.createSymbolicLink(link, fixture.entry());
        var prepared = DshPackageMetadata.prepare(link.toString()).orElseThrow();
        var original = identity(link);
        assertEquals(fixture.entry().toRealPath(), prepared.verify(original).orElseThrow().entryPath());
        var other = fixture();
        Files.delete(link);
        Files.createSymbolicLink(link, other.entry());
        assertTrue(prepared.verify(original).isEmpty());
        assertTrue(prepared.verify(identity(link)).isEmpty());
        // A declared bin pointing outside a package is not made local by a lexical bin path.
        Path loose = temporary.resolve("outside/lib/bin.js");
        Files.createDirectories(loose.getParent());
        Files.writeString(loose, "outside all package roots\n");
        Files.delete(fixture.entry());
        Files.createSymbolicLink(fixture.entry(), loose);
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isEmpty(),
            "an outside target cannot borrow the manifest beside its named link");
    }

    @Test void wrappersAndUnresolvedNamesRemainUnknown() throws Exception {
        assertTrue(DshPackageMetadata.prepare(null).isEmpty());
        assertTrue(DshPackageMetadata.prepare("dsh").isEmpty());
        assertTrue(DshPackageMetadata.prepare("./dsh").isEmpty());
        var fixture = fixture();
        for (String name : List.of("dsh.cmd", "dsh.CMD", "dsh.bat", "dsh.ps1", "dsh.sh", "dsh")) {
            Path wrapper = fixture.root().resolve(name);
            Files.writeString(wrapper, "exec node lib/bin.js\n");
            assertTrue(DshPackageMetadata.prepare(wrapper.toString()).isEmpty());
        }
    }

    @Test void unavailableFileIdentityCannotManufactureAVersion() throws Exception {
        var fixture = fixture();
        assumeTrue(!hasFileIdentity(fixture.entry()), "missing filesystem identity branch only");
        assertTrue(LaunchEntry.capture(fixture.entry().toString()).isEmpty());
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isEmpty());
        assertTrue(Files.isRegularFile(fixture.manifest()), "unknown did not delete or rewrite the declaration");
        assertEquals(VERSION, JSON.readTree(Files.readAllBytes(fixture.manifest())).path("version").asString());
    }

    private record Fixture(Path root, Path entry, Path manifest) {}

    private Fixture fixture() throws Exception {
        Path root = temporary.resolve("package-" + sequence++);
        Path entry = root.resolve("lib/bin.js");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "synthetic package entry\n");
        Path manifest = root.resolve("package.json");
        Files.writeString(manifest, declaration(VERSION).toString());
        return new Fixture(root, entry, manifest);
    }

    private static tools.jackson.databind.node.ObjectNode declaration(String version) {
        var body = JSON.createObjectNode().put("name", "@deepseek-ai/dsh").put("version", version);
        body.putObject("bin").put("dsh", "lib/bin.js");
        return body;
    }

    private static void requireIdentity(Path path) throws Exception {
        assumeTrue(hasFileIdentity(path), "positive package validation requires filesystem identity");
        assertTrue(LaunchEntry.capture(path.toString()).isPresent(), "observable identity must not be skipped as unavailable");
    }

    private static boolean hasFileIdentity(Path path) throws Exception {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey() != null
            && Files.readAttributes(path.toRealPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey() != null;
    }

    private static LaunchEntry identity(Path path) { return LaunchEntry.capture(path.toString()).orElseThrow(); }

    private static void reject(Fixture fixture, String document) throws Exception {
        Files.writeString(fixture.manifest(), document);
        assertTrue(DshPackageMetadata.prepare(fixture.entry().toString()).isEmpty(), "invalid declaration must remain unknown");
    }
}
