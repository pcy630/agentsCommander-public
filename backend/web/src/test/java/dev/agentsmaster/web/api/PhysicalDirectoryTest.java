package dev.agentsmaster.web.api;

import dev.agentsmaster.web.DirectoryAlias;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The identity rule itself, without a database: one physical directory has one answer whatever spelling
 * reaches it, and an unresolvable path has none at all (DG05).
 */
class PhysicalDirectoryTest {

    @Test
    void anAliasResolvesToTheSameDirectoryAsItsTarget(@TempDir Path temp) throws Exception {
        Path target = Files.createDirectories(temp.resolve("worktree"));
        Path alias = temp.resolve("worktree-alias");
        Assumptions.assumeTrue(DirectoryAlias.create(target, alias).isPresent(),
            "this host refused to create a junction/symlink; the alias fixture does not exist, so the test is"
                + " skipped and does not count as a pass");

        assertEquals(PhysicalDirectory.of(target), PhysicalDirectory.of(alias),
            "two names for one directory are one identity, so they cannot become two projects");
        assertEquals(target.toRealPath(), PhysicalDirectory.of(alias));
    }

    @Test
    void aMissingDirectoryFailsInsteadOfFallingBackToItsSpelling(@TempDir Path temp) {
        Path absent = temp.resolve("absent");

        assertThrows(IOException.class, () -> PhysicalDirectory.of(absent),
            "an unresolvable path must fail: returning its normalised spelling is the alias duplication itself");
    }

    @Test
    void aFileIsNotAProjectDirectory(@TempDir Path temp) throws Exception {
        Path file = Files.writeString(temp.resolve("README.md"), "not a worktree\n");

        assertThrows(IOException.class, () -> PhysicalDirectory.of(file));
    }
}
