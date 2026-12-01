package dev.agentsmaster.web.api;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.RepositoryException;
import dev.agentsmaster.web.DirectoryAlias;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The register form's four answers (defect 5a), each on a real filesystem.
 *
 * <p>The defect was not that resolution could fail — it was that five different failures produced one
 * {@code INVALID_REQUEST}, so the console could only say "请求内容不合法". Each case below used to be
 * indistinguishable from the others.
 */
class ProjectDirectoryServiceTest {

    @Test
    void anAbsentDirectorySaysSoInsteadOfInvalidRequest(@TempDir Path root) {
        var service = new ProjectDirectoryService(root.toString());
        assertCode(ErrorCode.DIRECTORY_NOT_FOUND,
            () -> service.resolve(root.resolve("missing").toString(), false));
    }

    @Test
    void aFileIsNotADirectory(@TempDir Path root) throws Exception {
        Path file = Files.writeString(root.resolve("notes.txt"), "x");
        var service = new ProjectDirectoryService(root.toString());
        assertCode(ErrorCode.DIRECTORY_NOT_A_DIRECTORY, () -> service.resolve(file.toString(), false));
    }

    @Test
    void creatingIsRefusedOutsideTheConfiguredRoot(@TempDir Path root) {
        var service = new ProjectDirectoryService(root.resolve("projects").toString());
        assertCode(ErrorCode.DIRECTORY_OUTSIDE_ROOT,
            () -> service.resolve(root.resolve("elsewhere").toString(), true));
    }

    @Test
    void creatingIsRefusedWhenTheDeploymentConfiguredNoRoot(@TempDir Path root) {
        var service = ProjectDirectoryService.withoutRoot();
        assertCode(ErrorCode.DIRECTORY_OUTSIDE_ROOT,
            () -> service.resolve(root.resolve("project").toString(), true));
    }

    @Test
    void creatingUnderTheRootMakesTheDirectoryAndReturnsItsRealPath(@TempDir Path root) throws Exception {
        Path projects = Files.createDirectories(root.resolve("projects"));
        var service = new ProjectDirectoryService(projects.toString());

        Path created = service.resolve(projects.resolve("临时短任务").toString(), true);

        assertTrue(Files.isDirectory(created));
        assertEquals(Path.of(projects.resolve("临时短任务").toString()).toRealPath(), created);
        // Registering it again is not a failure: the same path resolves and is the same project identity.
        assertEquals(created, service.resolve(projects.resolve("临时短任务").toString(), false));
    }

    @Test
    void aTraversalThatEscapesTheRootIsRefusedAfterNormalisation(@TempDir Path root) {
        var service = new ProjectDirectoryService(root.resolve("projects").toString());
        assertCode(ErrorCode.DIRECTORY_OUTSIDE_ROOT,
            () -> service.resolve(root.resolve("projects").resolve("../escaped").toString(), true));
        assertFalse(Files.exists(root.resolve("escaped")), "nothing may be created outside the root");
    }

    @Test
    void aBlankOrInvalidPathStaysAClientError(@TempDir Path root) {
        var service = new ProjectDirectoryService(root.toString());
        assertCode(ErrorCode.INVALID_REQUEST, () -> service.resolve("  ", false));
        assertCode(ErrorCode.INVALID_REQUEST, () -> service.resolve("x".repeat(5000), false));
    }

    // --- the local-project form (defect 4): only a folder name, always under the operator's root ---------

    @Test
    void aFolderNameIsOnePlainSegmentAndNothingElse(@TempDir Path root) {
        var service = new ProjectDirectoryService(root.toString());
        for (String name : List.of("/absolute/path", "C:\\absolute", "../escape", "a/b", "a\\b", ".", "..",
                "bad\0name", "x".repeat(256), "   "))
            assertCode(ErrorCode.DIRECTORY_NAME_INVALID, () -> service.inspectLocal(name), name);
        assertCode(ErrorCode.DIRECTORY_NAME_INVALID, () -> service.inspectLocal(null), "null");
    }

    @Test
    void chineseNamesAndInnerSpacesAreOrdinaryFolderNames(@TempDir Path root) {
        var service = new ProjectDirectoryService(root.toString());

        ProjectDirectoryService.LocalFolder folder = service.inspectLocal("  项目 一 二  ");

        assertEquals("项目 一 二", folder.folderName(), "outer whitespace is trimmed, inner spaces belong to the name");
        assertEquals(root.resolve("项目 一 二"), folder.target());
        assertFalse(folder.exists());
        assertNull(folder.canonical(), "an absent folder has no physical path to report");
    }

    @Test
    void anExistingFolderResolvesToItsPhysicalPath(@TempDir Path root) throws Exception {
        Path existing = Files.createDirectories(root.resolve("已有 项目"));
        var service = new ProjectDirectoryService(root.toString());

        ProjectDirectoryService.LocalFolder folder = service.inspectLocal(" 已有 项目 ");

        assertEquals(existing.toRealPath(), folder.canonical());
        assertTrue(folder.exists());
    }

    @Test
    void creatingAFolderReturnsItsRealPathAndInspectionSeesItAfterwards(@TempDir Path root) throws Exception {
        var service = new ProjectDirectoryService(root.toString());
        ProjectDirectoryService.LocalFolder missing = service.inspectLocal("新项目");

        Path created = service.createLocal(missing);

        assertEquals(root.resolve("新项目").toRealPath(), created);
        assertTrue(Files.isDirectory(created));
        assertEquals(created, service.inspectLocal("新项目").canonical());
    }

    @Test
    void aFolderAppearingAfterInspectionIsNotSilentlyAdopted(@TempDir Path root) throws Exception {
        var service = new ProjectDirectoryService(root.toString());
        var missing = service.inspectLocal("appeared");
        Path folder = Files.createDirectory(root.resolve("appeared"));
        Path sentinel = Files.writeString(folder.resolve("owner.txt"), "another creator");

        assertCode(ErrorCode.DIRECTORY_CONFIRMATION_REQUIRED, () -> service.createLocal(missing));
        assertEquals("another creator", Files.readString(sentinel));
    }

    @Test
    void aRegularFileIsNotAProjectDirectory(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("notes"), "x");
        var service = new ProjectDirectoryService(root.toString());
        assertCode(ErrorCode.DIRECTORY_NOT_A_DIRECTORY, () -> service.inspectLocal("notes"));
    }

    @Test
    void aRootThatWasNeverProvisionedIsUnreadableAndIsNotCreated(@TempDir Path root) {
        Path missing = root.resolve("projects");
        var service = new ProjectDirectoryService(missing.toString());

        assertCode(ErrorCode.DIRECTORY_UNREADABLE, () -> service.inspectLocal("project"));
        assertFalse(Files.exists(missing), "answering a question must not create the deployment's root");
    }

    @Test
    void aDeploymentWithoutARootRefusesLocalFolders(@TempDir Path root) {
        assertCode(ErrorCode.DIRECTORY_OUTSIDE_ROOT,
            () -> ProjectDirectoryService.withoutRoot().inspectLocal("project"));
    }

    @Test
    void aLinkThatLeavesTheRootIsRefused(@TempDir Path root) throws Exception {
        Path projects = Files.createDirectories(root.resolve("projects"));
        Path outside = Files.createDirectories(root.resolve("outside"));
        Assumptions.assumeTrue(DirectoryAlias.create(outside, projects.resolve("alias")).isPresent(),
            "this host refused to create a junction/symlink; the escaping-link fixture does not exist");

        var service = new ProjectDirectoryService(projects.toString());

        assertCode(ErrorCode.DIRECTORY_OUTSIDE_ROOT, () -> service.inspectLocal("alias"));
    }

    private static void assertCode(ErrorCode expected, Runnable action) {
        assertCode(expected, action, "");
    }

    private static void assertCode(ErrorCode expected, Runnable action, String message) {
        var failure = assertThrows(RepositoryException.class, action::run, message);
        assertEquals(expected, failure.code(), message);
    }
}
