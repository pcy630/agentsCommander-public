package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuthenticationKeyFileTest {
    @TempDir Path temporary;

    @Test void emptyInstallationCreatesACompletePrivateKeyAndRestartReusesIt() throws Exception {
        Path key=privateDirectory().resolve("auth.key");
        assertEquals(key,AuthenticationKeyFile.ensure(key,false));
        byte[] first=Files.readAllBytes(key);
        assertEquals(32,first.length);
        AuthenticationKeyFile.ensure(key,true);
        assertArrayEquals(first,Files.readAllBytes(key));
        if(Files.getFileStore(key).supportsFileAttributeView("posix"))
            assertEquals(PosixFilePermissions.fromString("rw-------"),Files.getPosixFilePermissions(key));
        else assertTrue(Files.getFileAttributeView(key,AclFileAttributeView.class).getAcl().stream()
            .filter(e->e.type()==AclEntryType.ALLOW).allMatch(e->e.principal().equals(owner(key))));
    }

    @Test void concurrentFirstStartsPublishOneCompleteKeyWithoutOverwritingIt() throws Exception {
        Path key=privateDirectory().resolve("auth.key");
        var start=new CountDownLatch(1);
        try(var workers=Executors.newFixedThreadPool(8)) {
            List<Future<byte[]>> results=new ArrayList<>();
            for(int i=0;i<8;i++)results.add(workers.submit(()->{
                assertTrue(start.await(5,TimeUnit.SECONDS));
                return Files.readAllBytes(AuthenticationKeyFile.ensure(key,false));
            }));
            start.countDown();
            byte[] expected=results.getFirst().get(10,TimeUnit.SECONDS);
            assertEquals(32,expected.length);
            for(var result:results)assertArrayEquals(expected,result.get(10,TimeUnit.SECONDS));
        }
        try(var paths=Files.list(key.getParent())){assertEquals(List.of(key),paths.toList());}
    }

    @Test void existingAdministratorCannotCreateOrReplaceAMissingOrMalformedKey() throws Exception {
        Path key=privateDirectory().resolve("auth.key");
        assertThrows(IllegalStateException.class,()->AuthenticationKeyFile.ensure(key,true));
        assertFalse(Files.exists(key));
        Files.createFile(key,privateAttributes(key.getParent()));Files.write(key,new byte[31]);
        assertThrows(IllegalStateException.class,()->AuthenticationKeyFile.ensure(key,true));
        assertThrows(IllegalStateException.class,()->AuthenticationKeyFile.ensure(key,false));
        assertEquals(31,Files.size(key));
    }

    @Test void existingBytesAreReusedRatherThanRegenerated() throws Exception {
        Path key=privateDirectory().resolve("auth.key");
        byte[] known=new byte[32];Arrays.fill(known,(byte)42);
        Files.createFile(key,privateAttributes(key.getParent()));Files.write(key,known);
        AuthenticationKeyFile.ensure(key,false);
        assertArrayEquals(known,Files.readAllBytes(key));
    }

    @Test void finalAndParentSymbolicLinksAreRejected() throws Exception {
        Path directory=privateDirectory(),real=directory.resolve("real.key"),link=directory.resolve("link.key");
        Files.createFile(real,privateAttributes(directory));Files.write(real,new byte[32]);
        try {Files.createSymbolicLink(link,real);}catch(UnsupportedOperationException|java.io.IOException unavailable){assumeTrue(false,"Symbolic links unavailable on this host");}
        assertThrows(IllegalStateException.class,()->AuthenticationKeyFile.ensure(link,false));
        Path parentLink=temporary.resolve("linked-directory");Files.createSymbolicLink(parentLink,directory);
        assertThrows(IllegalStateException.class,()->AuthenticationKeyFile.ensure(parentLink.resolve("new.key"),false));
        assertFalse(Files.exists(directory.resolve("new.key")));
    }

    @Test void groupReadableKeyAndWritableParentAreRejectedOnPosix() throws Exception {
        Path directory=privateDirectory(),key=directory.resolve("auth.key");
        assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        Files.createFile(key,privateAttributes(directory));Files.write(key,new byte[32]);
        Files.setPosixFilePermissions(key,PosixFilePermissions.fromString("rw-r-----"));
        assertThrows(IllegalStateException.class,()->AuthenticationKeyFile.ensure(key,false));
        Files.setPosixFilePermissions(key,PosixFilePermissions.fromString("rw-------"));
        Files.setPosixFilePermissions(directory,PosixFilePermissions.fromString("rwxrwx---"));
        assertThrows(IllegalStateException.class,()->AuthenticationKeyFile.ensure(key,false));
    }

    @Test void keysInsideTheCheckoutAndMissingParentDirectoriesAreRejected() throws Exception {
        Path inside=Path.of("target","never-create-auth.key").toAbsolutePath();
        assertThrows(IllegalStateException.class,()->AuthenticationKeyFile.ensure(inside,false));
        assertFalse(Files.exists(inside));
        Path absent=temporary.resolve("absent").resolve("auth.key");
        assertThrows(IllegalStateException.class,()->AuthenticationKeyFile.ensure(absent,false));
        assertFalse(Files.exists(absent.getParent()));
    }

    @Test void databaseReadFailureDoesNotCreateAKey() throws Exception {
        Path key=privateDirectory().resolve("auth.key");
        var unavailable=new org.springframework.jdbc.core.JdbcTemplate(
            new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:unavailable:auth-test"));
        assertThrows(org.springframework.dao.DataAccessException.class,()->new SecurityConfiguration()
            .authenticationKeyFile(unavailable,new dev.agentsmaster.persistence.release.SchemaReady(31),key.toString()));
        assertFalse(Files.exists(key));
    }

    Path privateDirectory() throws Exception {
        Path directory=Files.createDirectory(temporary.resolve(UUID.randomUUID().toString()));
        if(Files.getFileStore(directory).supportsFileAttributeView("posix"))
            Files.setPosixFilePermissions(directory,PosixFilePermissions.fromString("rwx------"));
        else Files.getFileAttributeView(directory,AclFileAttributeView.class).setAcl(privateAcl(directory));
        return directory;
    }
    static FileAttribute<?>[] privateAttributes(Path directory) throws java.io.IOException {
        if(Files.getFileStore(directory).supportsFileAttributeView("posix"))
            return new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))};
        List<AclEntry> acl=privateAcl(directory);
        return new FileAttribute<?>[]{new FileAttribute<List<AclEntry>>(){public String name(){return "acl:acl";}public List<AclEntry> value(){return acl;}}};
    }
    static List<AclEntry> privateAcl(Path path) throws java.io.IOException {
        return List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(Files.getOwner(path))
            .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build());
    }
    static UserPrincipal owner(Path path){try{return Files.getOwner(path);}catch(java.io.IOException e){throw new AssertionError(e);}}
}
