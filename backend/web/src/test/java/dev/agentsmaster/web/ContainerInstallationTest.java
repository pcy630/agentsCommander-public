package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ContainerInstallationTest {
    @TempDir Path directory;
    @Test void fixedMarkerLoadsBeforeHostTrustExistsAndMismatchNeverInitializes() throws Exception {
        Path marker=directory.resolve("marker.properties"), config=directory.resolve("install.properties");
        String ids="installation.id=installation\ndeployment.id=deployment\nstorage.id=storage\nrestore.epoch="+"a".repeat(64)+"\ninstall.operation="+"b".repeat(64)+"\n";
        Files.writeString(marker,ids);
        var values=new Properties();values.load(new java.io.StringReader(ids));
        values.setProperty("install.marker",marker.toString());
        for(String key:java.util.List.of("trust.public-key","evidence.root","live.identity","helper.executable","helper.script","helper.state-root","helper.socket-root"))
            values.setProperty(key,directory.resolve(key).toString());
        try(var writer=Files.newBufferedWriter(config)){values.store(writer,null);}
        var loaded=assertDoesNotThrow(()->ContainerInstallation.load(config));
        assertEquals("installation",loaded.installation().installationId());
        assertFalse(Files.exists(loaded.publicKey()),"absent unbound trust does not block setup or login");
        assertThrows(RuntimeException.class,()->ContainerInstallation.attach(loaded),"missing live file cannot create/borrow an incarnation");
        Files.writeString(marker,ids.replace("storage.id=storage","storage.id=other"));
        assertThrows(IllegalArgumentException.class,()->ContainerInstallation.load(config));
        Files.delete(marker);
        assertThrows(IllegalArgumentException.class,()->ContainerInstallation.load(config));
    }
}
