package dev.agentsmaster.web;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** Prepares the external console key without ever publishing a partial or replacing an existing key. */
public final class AuthenticationKeyFile {
    private AuthenticationKeyFile() {}

    public static Path ensure(Path keyFile,boolean administratorExists) {
        Path key=Objects.requireNonNull(keyFile,"Auth key path required").toAbsolutePath().normalize();
        try {
            validateLocation(key);
            if(Files.exists(key,LinkOption.NOFOLLOW_LINKS))return validateKey(key);
            if(administratorExists)throw new IllegalStateException("Existing administrator requires the original auth key");
            Path temporary=Files.createTempFile(key.getParent(),".auth-key-",".tmp",privateAttributes(key.getParent()));
            byte[] bytes=TotpService.random(32);
            try {
                try(var output=FileChannel.open(temporary,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
                    ByteBuffer buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())output.write(buffer);output.force(true);
                }
                validateKey(temporary);
                validateLocation(key);
                // A hard link publishes all 32 durable bytes at once, and fails if a peer won.
                // ATOMIC_MOVE alone is unsuitable: some providers replace an existing destination.
                try {Files.createLink(key,temporary);}catch(FileAlreadyExistsException peerWon) {/* Validate the winner below. */}
                return validateKey(key);
            } finally {Arrays.fill(bytes,(byte)0);Files.deleteIfExists(temporary);}
        } catch(IOException|UnsupportedOperationException e) {
            throw new IllegalStateException("Auth key requires an existing private directory and atomic hard-link support",e);
        }
    }

    private static void validateLocation(Path key) throws IOException {
        Path working=Path.of("").toAbsolutePath().normalize(),checkout=working;
        for(Path ancestor=working;ancestor!=null;ancestor=ancestor.getParent())
            if(Files.exists(ancestor.resolve(".git"),LinkOption.NOFOLLOW_LINKS)){checkout=ancestor;break;}
        if(key.startsWith(checkout))throw new IllegalStateException("Auth key must be outside the application checkout");
        Path parent=key.getParent();
        if(parent==null||!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS))throw new IllegalStateException("Auth key parent directory must already exist");
        for(Path ancestor=parent;ancestor!=null;ancestor=ancestor.getParent())
            if(Files.isSymbolicLink(ancestor))throw new IllegalStateException("Auth key ancestors must not be symbolic links");
        requirePrivate(parent,true);
    }

    private static Path validateKey(Path key) throws IOException {
        if(Files.isSymbolicLink(key)||!Files.isRegularFile(key,LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("Auth key must be a regular file, not a symbolic link");
        requirePrivate(key,false);
        try(var input=FileChannel.open(key,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
            if(input.size()!=32)throw new IllegalStateException("Auth key must contain 32 bytes");
        }
        return key;
    }

    private static void requirePrivate(Path path,boolean directory) throws IOException {
        var posix=Files.getFileAttributeView(path,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(posix!=null) {
            Set<PosixFilePermission> permissions=posix.readAttributes().permissions();
            if(directory ? !permissions.equals(PosixFilePermissions.fromString("rwx------")) :
                    !permissions.contains(PosixFilePermission.OWNER_READ)||permissions.stream().anyMatch(p->p.name().startsWith("GROUP_")||p.name().startsWith("OTHERS_")))
                throw new IllegalStateException("Auth key directory must be 0700 and key permissions private");
            return;
        }
        var acl=Files.getFileAttributeView(path,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(acl==null)throw new IllegalStateException("Auth key filesystem must support POSIX permissions or private ACLs");
        UserPrincipal owner=Files.getOwner(path,LinkOption.NOFOLLOW_LINKS);
        if(acl.getAcl().stream().anyMatch(entry->entry.type()==AclEntryType.ALLOW&&!entry.principal().equals(owner)))
            throw new IllegalStateException("Auth key directory and key ACLs must allow only their owner");
    }

    private static FileAttribute<?>[] privateAttributes(Path directory) throws IOException {
        if(Files.getFileAttributeView(directory,PosixFileAttributeView.class)!=null)
            return new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))};
        if(Files.getFileAttributeView(directory,AclFileAttributeView.class)==null)
            throw new IllegalStateException("Auth key filesystem must support private creation permissions");
        List<AclEntry> entries=List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW)
            .setPrincipal(Files.getOwner(directory)).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build());
        return new FileAttribute<?>[]{new FileAttribute<List<AclEntry>>() {
            public String name(){return "acl:acl";}
            public List<AclEntry> value(){return entries;}
        }};
    }
}
