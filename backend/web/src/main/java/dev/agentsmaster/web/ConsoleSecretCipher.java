package dev.agentsmaster.web;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Short-lived setup envelopes use purpose/row AAD, independent of the legacy actor TOTP AAD. */
public final class ConsoleSecretCipher {
    private final byte[] key;

    public ConsoleSecretCipher(Path externalKey) {
        // The web/maintenance entry already applies AuthenticationKeyFile's parent-directory policy.
        // Retain the original reader's length, file and private-permission checks here as well.
        new TotpService(externalKey, Clock.systemUTC());
        try { key = Files.readAllBytes(externalKey); }
        catch (java.io.IOException unavailable) { throw new IllegalStateException("Console encryption unavailable"); }
        if (key.length != 32) throw new IllegalStateException("Console encryption unavailable");
    }

    public String encrypt(String context, String value) {
        byte[] clear = value.getBytes(StandardCharsets.UTF_8), nonce = TotpService.random(12);
        try {
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, context, nonce);
            return Base64.getEncoder().encodeToString(nonce) + "." + Base64.getEncoder().encodeToString(cipher.doFinal(clear));
        } catch (GeneralSecurityException unavailable) { throw new IllegalStateException("Console encryption unavailable"); }
        finally { Arrays.fill(clear, (byte) 0); }
    }

    public String decrypt(String context, String value) {
        byte[] clear = null;
        try {
            String[] parts = value.split("\\.", -1);
            if (parts.length != 2) throw new IllegalArgumentException();
            clear = cipher(Cipher.DECRYPT_MODE, context, Base64.getDecoder().decode(parts[0]))
                    .doFinal(Base64.getDecoder().decode(parts[1]));
            return new String(clear, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException unavailable) {
            throw new IllegalStateException("Console encrypted state unavailable");
        } finally { if (clear != null) Arrays.fill(clear, (byte) 0); }
    }

    private Cipher cipher(int mode, String context, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(("console-setup-v1:" + context).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }
}
