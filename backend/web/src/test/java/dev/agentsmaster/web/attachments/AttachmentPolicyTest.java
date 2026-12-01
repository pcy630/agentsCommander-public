package dev.agentsmaster.web.attachments;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AttachmentPolicyTest {
    private final AttachmentPolicy policy = AttachmentPolicy.standard();

    @Test
    void renamedExecutablesAreRejectedForEveryArchiveExtension() {
        for (String extension : new String[]{"zip", "tar", "gz", "tgz", "7z", "rar"})
            assertNull(policy.classify("payload." + extension, new byte[]{77, 90, 0, 1}), extension);
    }

    @Test
    void supportedArchiveSignaturesRemainAccepted() {
        Map<String, byte[]> signatures = Map.of(
            "zip", new byte[]{80,75,3,4}, "gz", new byte[]{31,(byte)139,8,0,0,0,0,0,0,0},
            "tgz", new byte[]{31,(byte)139,8,0,0,0,0,0,0,0},
            "7z", new byte[]{55,122,(byte)188,(byte)175,39,28},
            "rar", new byte[]{82,97,114,33,26,7,0});
        signatures.forEach((extension, bytes) -> assertEquals("archive",
            policy.classify("source." + extension, bytes).kind(), extension));
        assertEquals("archive", policy.classify("v5.rar", new byte[]{82,97,114,33,26,7,1,0}).kind());
        byte[] tar = new byte[512];
        System.arraycopy("notes.txt".getBytes(StandardCharsets.US_ASCII), 0, tar, 0, 9);
        System.arraycopy("ustar\0".getBytes(StandardCharsets.US_ASCII), 0, tar, 257, 6);
        Arrays.fill(tar, 148, 156, (byte)' ');
        int checksum = 0;
        for (byte value : tar) checksum += value & 255;
        byte[] octal = String.format("%06o\0 ", checksum).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(octal, 0, tar, 148, 8);
        assertEquals("archive", policy.classify("source.tar", tar).kind());
    }

    @Test
    void anInvalidOrIncompleteUtf8TailIsNotSilentlyDiscarded() {
        assertNull(policy.classify("notes.txt", new byte[]{65,(byte)255}));
        assertNull(policy.classify("notes.txt", new byte[]{65,(byte)0xe4,(byte)0xb8}));
    }
}
