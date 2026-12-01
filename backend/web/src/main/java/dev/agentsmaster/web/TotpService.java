package dev.agentsmaster.web;

import java.nio.file.*;
import java.security.*;
import java.security.spec.KeySpec;
import java.time.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Console secrets only. External AES key never goes into a project container or database. */
public final class TotpService {
    private final byte[] key;
    private final Clock clock;
    public TotpService(Path externalKey,Clock clock){
        try {
            Path path=externalKey.toRealPath();
            Path working=Path.of("").toAbsolutePath().normalize();
            if(path.startsWith(working)||Files.isSymbolicLink(externalKey)||!Files.isRegularFile(path))throw new IllegalArgumentException("External auth key required");
            if(Files.getFileStore(path).supportsFileAttributeView("posix")){
                var permissions=Files.getPosixFilePermissions(path);
                if(permissions.stream().anyMatch(p->p.name().startsWith("GROUP_")||p.name().startsWith("OTHERS_")))throw new IllegalArgumentException("Auth key permissions must be private");
            }
            key=Files.readAllBytes(path);if(key.length!=32)throw new IllegalArgumentException("Auth key must contain 32 bytes");this.clock=clock;
        }catch(java.io.IOException e){throw new IllegalStateException("External auth key unavailable");}
    }
    public String encrypt(UUID actor,String base32){
        byte[] seed=decode(base32);if(seed.length<20||seed.length>64)throw new IllegalArgumentException("TOTP seed length invalid");
        byte[] nonce=random(12);
        try{Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(actor.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(nonce)+"."+Base64.getEncoder().encodeToString(cipher.doFinal(seed));
        }catch(GeneralSecurityException e){throw new IllegalStateException("Console encryption unavailable");}finally{Arrays.fill(seed,(byte)0);}
    }
    /** Proves key continuity using the existing actor AAD/tag, without exposing its seed or requiring a code. */
    boolean authenticatesCiphertext(UUID actor,String encrypted){
        if(actor==null||encrypted==null)return false;
        byte[] seed=null;
        try{String[] parts=encrypted.split("\\.",-1);if(parts.length!=2)return false;
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,Base64.getDecoder().decode(parts[0])));
            cipher.updateAAD(actor.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));seed=cipher.doFinal(Base64.getDecoder().decode(parts[1]));
            return seed.length>=20&&seed.length<=64;
        }catch(GeneralSecurityException|IllegalArgumentException unavailable){return false;}finally{if(seed!=null)Arrays.fill(seed,(byte)0);}
    }
    public long acceptedCounter(UUID actor,String encrypted,String code,long previous){
        if(code==null||!code.matches("[0-9]{6}"))return -1;
        byte[] seed=null;
        try{String[] parts=encrypted.split("\\.",-1);if(parts.length!=2)return -1;Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,Base64.getDecoder().decode(parts[0])));cipher.updateAAD(actor.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));seed=cipher.doFinal(Base64.getDecoder().decode(parts[1]));
            long current=clock.instant().getEpochSecond()/30;
            for(long counter=current+1;counter>=current-1;counter--)if(counter>previous&&MessageDigest.isEqual(code.getBytes(java.nio.charset.StandardCharsets.US_ASCII),value(seed,counter).getBytes(java.nio.charset.StandardCharsets.US_ASCII)))return counter;
            return -1;
        }catch(GeneralSecurityException|IllegalArgumentException e){return -1;}finally{if(seed!=null)Arrays.fill(seed,(byte)0);}
    }
    static String value(byte[] seed,long counter)throws GeneralSecurityException{
        Mac mac=Mac.getInstance("HmacSHA1");mac.init(new SecretKeySpec(seed,"HmacSHA1"));byte[] data=mac.doFinal(java.nio.ByteBuffer.allocate(8).putLong(counter).array());int offset=data[19]&15;
        return String.format(java.util.Locale.ROOT,"%06d",(java.nio.ByteBuffer.wrap(data,offset,4).getInt()&0x7fffffff)%1000000);
    }
    public static String passwordHash(char[] password){
        if(password.length<12||password.length>1024)throw new IllegalArgumentException("Password must contain 12 to 1024 characters");byte[] salt=random(16);
        return "pbkdf2-sha256$600000$"+Base64.getEncoder().encodeToString(salt)+"$"+Base64.getEncoder().encodeToString(derive(password,salt,600000));
    }
    public static boolean passwordMatches(char[] password,String hash){
        if(password.length>1024)return false;
        try{String[] p=hash.split("\\$");if(p.length!=4||!p[0].equals("pbkdf2-sha256")||!p[1].equals("600000"))return false;
            return MessageDigest.isEqual(Base64.getDecoder().decode(p[3]),derive(password,Base64.getDecoder().decode(p[2]),600000));
        }catch(IllegalArgumentException e){return false;}
    }
    private static byte[] derive(char[] password,byte[] salt,int rounds){PBEKeySpec spec=new PBEKeySpec(password,salt,rounds,256);try{return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();}catch(GeneralSecurityException e){throw new IllegalStateException("Console password hashing unavailable");}finally{spec.clearPassword();}}
    public static String recoveryHash(String code){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(GeneralSecurityException e){throw new IllegalStateException();}}
    public static byte[] random(int count){byte[] value=new byte[count];new SecureRandom().nextBytes(value);return value;}
    private static byte[] decode(String text){if(text==null||!text.matches("[A-Z2-7]{32,104}"))throw new IllegalArgumentException("Invalid TOTP seed");var out=new java.io.ByteArrayOutputStream();int buffer=0,bits=0;for(char c:text.toCharArray()){int n="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c);buffer=(buffer<<5)|n;bits+=5;if(bits>=8){bits-=8;out.write((buffer>>bits)&255);}}return out.toByteArray();}
}
