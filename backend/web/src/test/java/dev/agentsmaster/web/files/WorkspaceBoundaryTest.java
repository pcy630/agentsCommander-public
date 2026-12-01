package dev.agentsmaster.web.files;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceBoundaryTest {
    @TempDir Path temporary;

    @Test void windowsOpenedRootRemainsAnchoredAfterItsRenameAndReplacement() throws Exception {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path ancestor = Files.createDirectory(temporary.resolve("ancestor"));
        Path project = Files.createDirectory(ancestor.resolve("project"));
        Files.writeString(project.resolve("a.txt"), "inside");
        try (var access = new WorkspacePathAccess(project)) {
            Files.move(project, temporary.resolve("replaced"));
            Files.createDirectory(project);
            Files.writeString(project.resolve("a.txt"), "secret");
            Files.writeString(project.resolve("outside-only.txt"), "secret");
            assertEquals(List.of("a.txt"), access.list("", 0, 10).stream().map(ProjectFilesService.Entry::name).toList());
            try (var file = access.open("a.txt")) {
                assertEquals("inside", new String(file.input().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                file.unchanged(6);
            }
        }
    }

    @Test void highOffsetsDoNotMaterializeOrReadAttributesForSkippedEntries() throws Exception {
        AtomicInteger attributesRead = new AtomicInteger();
        Class<?> readerType = Class.forName(WorkspacePathAccess.class.getName() + "$AttributeReader");
        Object reader = Proxy.newProxyInstance(readerType.getClassLoader(), new Class<?>[]{readerType},
            (proxy, method, arguments) -> {
                attributesRead.incrementAndGet();
                return Files.readAttributes(temporary, java.nio.file.attribute.BasicFileAttributes.class);
            });
        DirectoryStream<Path> stream = new DirectoryStream<>() {
            public java.util.Iterator<Path> iterator() {
                return java.util.stream.IntStream.range(0, 20_000).mapToObj(n -> Path.of("file-" + n)).iterator();
            }
            public void close() {}
        };
        var collect = WorkspacePathAccess.class.getDeclaredMethod("collect", DirectoryStream.class,
            readerType, String.class, int.class, int.class);
        collect.setAccessible(true);
        assertEquals(List.of(), collect.invoke(null, stream, reader, "", Integer.MAX_VALUE, 1));
        assertEquals(0, attributesRead.get(), "Skipped entries must not allocate metadata/page entries");
    }

    @Test void simultaneousListingsAreBoundedAndReleaseCapacity() throws Exception {
        var entered = new CountDownLatch(2);
        var resume = new CountDownLatch(1);
        var service = new ProjectFilesService(id -> {
            entered.countDown();
            try { assertTrue(resume.await(10, TimeUnit.SECONDS)); }
            catch (InterruptedException failure) { throw new AssertionError(failure); }
            return temporary;
        });
        var id = java.util.UUID.randomUUID();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> service.list(id, "", 0, 1));
            var second = executor.submit(() -> service.list(id, "", 0, 1));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertEquals(ProjectFilesException.Code.FILES_UNAVAILABLE,
                    assertThrows(ProjectFilesException.class, () -> service.list(id, "", 0, 1)).code());
            } finally { resume.countDown(); }
            assertTrue(first.get(10, TimeUnit.SECONDS).entries().isEmpty());
            assertTrue(second.get(10, TimeUnit.SECONDS).entries().isEmpty());
            assertTrue(service.list(id, "", 0, 1).entries().isEmpty());
        }
    }

    @Test void openWorkspaceStillAllowsOrdinaryConcurrentChildMutations() throws Exception {
        try (var access = new WorkspacePathAccess(temporary)) {
            Path created = temporary.resolve("created.txt");
            Files.writeString(created, "created");
            Files.writeString(created, "updated");
            Path renamed = temporary.resolve("renamed.txt");
            Files.move(created, renamed);
            assertEquals("updated", Files.readString(renamed));
            Path directory = Files.createDirectory(temporary.resolve("new-directory"));
            Files.writeString(directory.resolve("nested.txt"), "nested");
            Files.delete(directory.resolve("nested.txt"));
            Files.delete(directory);
            Files.delete(renamed);
            assertFalse(Files.exists(renamed));
        }
    }
}
