package dev.agentsmaster.runner.workflow.qualification;

import dev.agentsmaster.persistence.workflow.qualification.ExecutionProfileKey;
import dev.agentsmaster.runtime.process.LaunchEntry;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Fingerprints only the configured executable and installed code artifacts, never auth-file contents. */
public final class RuntimeFingerprint {
    private RuntimeFingerprint() { }
    /** Shared with the explicit native fixture; code artifact limits remain independent. */
    public static final long MAX_EXECUTABLE_BYTES=512L*1024*1024;
    public static String executable(LaunchEntry entry) throws Exception {
        if(!entry.unchanged()) throw new IllegalStateException("EXECUTABLE_IDENTITY_UNAVAILABLE");
        long expected=Files.size(entry.realPath());
        if(expected>MAX_EXECUTABLE_BYTES) throw new IllegalStateException("EXECUTABLE_IDENTITY_UNAVAILABLE");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        byte[] buffer=new byte[65536],head=new byte[4];int headBytes=0;long count=0;
        try(InputStream input=Files.newInputStream(entry.realPath())) {
            int read;
            while((read=input.read(buffer))!=-1) {
                if(read==0)continue;
                if(read>MAX_EXECUTABLE_BYTES-count || read>expected-count)
                    throw new IllegalStateException("EXECUTABLE_CHANGED_DURING_READ");
                int copy=Math.min(read,head.length-headBytes);
                if(copy>0){System.arraycopy(buffer,0,head,headBytes,copy);headBytes+=copy;}
                digest.update(buffer,0,read);count+=read;
            }
        }
        if(count!=expected || Files.size(entry.realPath())!=expected || !entry.unchanged())
            throw new IllegalStateException("EXECUTABLE_CHANGED_DURING_READ");
        // A JS/shell shim is not the native CLI image whose digest this first slice promises to bind.
        boolean image=count>4 && headBytes==4 && ((head[0]==0x7f && head[1]=='E' && head[2]=='L' && head[3]=='F')
            || (head[0]=='M' && head[1]=='Z'));
        if(!image) throw new IllegalStateException("NATIVE_EXECUTABLE_IDENTITY_REQUIRED");
        return HexFormat.of().formatHex(digest.digest());
    }
    public static String artifact(Class<?> anchor) throws Exception {
        var location=anchor.getProtectionDomain().getCodeSource().getLocation();
        if(!"file".equals(location.getProtocol())) return jarArtifact(anchor,location);
        Path path=Path.of(location.toURI()).toRealPath();
        if(Files.isRegularFile(path)) {
            if(Files.size(path)>268435456) throw new IllegalStateException("BUILD_ARTIFACT_TOO_LARGE");
            return ExecutionProfileKey.sha256(Files.readAllBytes(path));
        }
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(var walk=Files.walk(path)) {
            var classes=walk.filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))
                .sorted(Comparator.comparing(p->path.relativize(p).toString())).limit(10001).toList();
            if(classes.isEmpty() || classes.size()>10000) throw new IllegalStateException("BUILD_ARTIFACT_INCOMPLETE");
            long total=0;
            for(Path file:classes) {
                long size=Files.size(file);total+=size;
                if(size>16777216 || total>134217728) throw new IllegalStateException("BUILD_ARTIFACT_TOO_LARGE");
                bytes.write(path.relativize(file).toString().replace('\\','/').getBytes(StandardCharsets.UTF_8));
                bytes.write(0); bytes.write(ExecutionProfileKey.sha256(Files.readAllBytes(file)).getBytes(StandardCharsets.US_ASCII)); bytes.write(0);
            }
        }
        return ExecutionProfileKey.sha256(bytes.toByteArray());
    }
    private static String jarArtifact(Class<?> anchor,java.net.URL location) throws Exception {
        if(!"jar".equals(location.getProtocol()) || !(location.openConnection() instanceof java.net.JarURLConnection connection))
            throw new IllegalStateException("BUILD_ARTIFACT_FORMAT_UNAVAILABLE");
        if(!java.util.Set.of("file","nested").contains(connection.getJarFileURL().getProtocol()))
            throw new IllegalStateException("LOCAL_BUILD_ARTIFACT_REQUIRED");
        // Spring Boot's nested JarFile is owned/cached by the class loader; do not close that shared file.
        var jar=connection.getJarFile();
        String anchorEntry=anchor.getName().replace('.','/')+".class";
        String prefix=jar.getJarEntry(anchorEntry)!=null?"":connection.getEntryName();
        if(prefix==null) throw new IllegalStateException("BUILD_ARTIFACT_SCOPE_UNAVAILABLE");
        if(!prefix.isEmpty() && !prefix.endsWith("/")) prefix+="/";
        if(jar.getJarEntry(prefix+anchorEntry)==null) throw new IllegalStateException("BUILD_ARTIFACT_SCOPE_UNAVAILABLE");
        final String scope=prefix;
        var entries=jar.stream().filter(e->!e.isDirectory() && e.getName().startsWith(scope))
            .sorted(Comparator.comparing(java.util.jar.JarEntry::getName)).limit(10001).toList();
        if(entries.isEmpty() || entries.size()>10000) throw new IllegalStateException("BUILD_ARTIFACT_INCOMPLETE");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();long total=0;
        for(var entry:entries) {
            byte[] data;
            try(var input=jar.getInputStream(entry)) {data=input.readNBytes(16777217);}
            total+=data.length;
            if(data.length>16777216 || total>134217728) throw new IllegalStateException("BUILD_ARTIFACT_TOO_LARGE");
            bytes.write(entry.getName().substring(scope.length()).getBytes(StandardCharsets.UTF_8));bytes.write(0);
            bytes.write(ExecutionProfileKey.sha256(data).getBytes(StandardCharsets.US_ASCII));bytes.write(0);
        }
        return ExecutionProfileKey.sha256(bytes.toByteArray());
    }
    public static String application(Class<?>... anchors) throws Exception {
        StringBuilder joined=new StringBuilder();
        for(Class<?> anchor:java.util.Arrays.stream(anchors).sorted(Comparator.comparing(Class::getName)).toList())
            joined.append(anchor.getName()).append(':').append(artifact(anchor)).append('\n');
        return ExecutionProfileKey.sha256(joined.toString().getBytes(StandardCharsets.UTF_8));
    }
}
