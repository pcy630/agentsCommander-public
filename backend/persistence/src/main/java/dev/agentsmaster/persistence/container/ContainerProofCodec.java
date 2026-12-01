package dev.agentsmaster.persistence.container;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Strict production v2 evidence codec. No private signing material enters this class. */
public final class ContainerProofCodec {
    public static final String DOMAIN = "agentsmaster-container-proof-v2\n";
    public static final int MAX_EVIDENCE_BYTES = 1048576;
    public static final int MAX_INTENTS = 1024;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String,Object> SCHEMA = schema();
    private ContainerProofCodec() {}
    public record LaunchInput(String executable, List<String> arguments, String workingDirectory,
                              Map<String,String> environmentOverrides) {
        public LaunchInput { arguments=List.copyOf(arguments); environmentOverrides=Map.copyOf(environmentOverrides); }
    }
    public record Verified(Map<String,Object> payload, byte[] envelope, String digest) {
        public Verified { payload=immutableMap(payload); envelope=envelope.clone(); }
        @Override public byte[] envelope() { return envelope.clone(); }
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> immutableMap(Map<String,Object> input) {
        Map<String,Object> result=new LinkedHashMap<>(); input.forEach((k,v)->result.put(k,immutable(v)));
        return Collections.unmodifiableMap(result);
    }
    @SuppressWarnings("unchecked") private static Object immutable(Object value) {
        if(value instanceof Map<?,?> map)return immutableMap((Map<String,Object>)map);
        if(value instanceof List<?> list)return Collections.unmodifiableList(list.stream().map(ContainerProofCodec::immutable).toList());
        return value;
    }
    static void require(boolean condition,String reason) { if(!condition)throw new IllegalArgumentException(reason); }
    static boolean hex(String value) { return value!=null && value.matches("[0-9a-f]{64}"); }
    public static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch(GeneralSecurityException e){throw new IllegalStateException(e);}
    }
    public static String keyId(PublicKey key) { return sha256(key.getEncoded()); }
    public static String digest(Map<String,Object> payload) {
        byte[] p=canonical(payload),d=DOMAIN.getBytes(StandardCharsets.US_ASCII);
        byte[] all=Arrays.copyOf(d,d.length+p.length);System.arraycopy(p,0,all,d.length,p.length);return sha256(all);
    }
    public static byte[] canonical(Object value) {
        StringBuilder out=new StringBuilder();write(value,out,0);return out.toString().getBytes(StandardCharsets.US_ASCII);
    }
    private static void write(Object value,StringBuilder out,int depth) {
        require(depth<=16,"JSON depth exceeded");
        if(value==null){out.append("null");return;}
        if(value instanceof String s){quote(s,out);return;}
        if(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long){require(((Number)value).longValue()>=0,"negative integer");out.append(value);return;}
        if(value instanceof Map<?,?> map){
            List<String> keys=new ArrayList<>();for(Object key:map.keySet()){require(key instanceof String,"nonstring key");keys.add((String)key);}Collections.sort(keys);
            out.append('{');boolean comma=false;for(String key:keys){if(comma)out.append(',');quote(key,out);out.append(':');write(map.get(key),out,depth+1);comma=true;}out.append('}');return;
        }
        if(value instanceof List<?> list){out.append('[');boolean comma=false;for(Object item:list){if(comma)out.append(',');write(item,out,depth+1);comma=true;}out.append(']');return;}
        throw new IllegalArgumentException("unsupported JSON value");
    }
    private static void quote(String s,StringBuilder out) {
        out.append('"');for(int i=0;i<s.length();i++){
            char ch=s.charAt(i);require(ch<=127,"non-ASCII signed text");
            switch(ch){
                case '"' -> out.append("\\\""); case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b"); case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n"); case '\r' -> out.append("\\r");case '\t' -> out.append("\\t");
                default -> {if(ch<32 || ch==127)out.append(String.format(Locale.ROOT,"\\u%04x",(int)ch));else out.append(ch);}
            }
        }out.append('"');
    }
    public static String commandHash(LaunchInput input) {
        require(input!=null,"launch input required");require(input.arguments().size()<=4096 && input.environmentOverrides().size()<=4096,"launch count exceeded");
        require(!input.executable().isEmpty(),"empty executable");
        String directory=input.workingDirectory();Path cwd=Path.of(directory);
        boolean posix=directory.startsWith("/") && !directory.contains("//") &&
            Arrays.stream(directory.split("/",-1)).noneMatch(part->part.equals(".") || part.equals("..")) &&
            (directory.equals("/") || !directory.endsWith("/"));
        require(posix || (cwd.isAbsolute() && cwd.normalize().toString().equals(directory)),"working directory must be absolute normalized");
        try {
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes);
            out.write("agentsmaster-launch-spec-v1\n".getBytes(StandardCharsets.US_ASCII));field(out,input.executable());
            out.writeInt(input.arguments().size());for(String arg:input.arguments())field(out,arg);field(out,input.workingDirectory());
            List<String> keys=new ArrayList<>(input.environmentOverrides().keySet());
            keys.sort((a,b)->Arrays.compareUnsigned(utf8(a),utf8(b)));out.writeInt(keys.size());
            for(String key:keys){require(!key.isEmpty() && !key.contains("="),"invalid environment name");field(out,key);field(out,input.environmentOverrides().get(key));}
            require(bytes.size()<=MAX_EVIDENCE_BYTES,"launch too large");return sha256(bytes.toByteArray());
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    private static void field(DataOutputStream out,String value)throws java.io.IOException {byte[] b=utf8(value);require((long)out.size()+b.length+4<=MAX_EVIDENCE_BYTES,"launch too large");out.writeInt(b.length);out.write(b);}
    private static byte[] utf8(String value){
        require(value!=null && value.indexOf(0)<0,"invalid launch string");
        try{ByteBuffer b=StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(value));require(b.remaining()<=65536,"launch string too large");byte[] result=new byte[b.remaining()];b.get(result);return result;}
        catch(java.nio.charset.CharacterCodingException e){throw new IllegalArgumentException("invalid UTF-16",e);}
    }
    @SuppressWarnings("unchecked") static Map<String,Object> parse(byte[] bytes) {
        require(bytes!=null && bytes.length>0 && bytes.length<=MAX_EVIDENCE_BYTES,"invalid evidence size");
        try { Object value=JSON.readValue(bytes,Object.class);require(value instanceof Map<?,?>,"object required");return (Map<String,Object>)value; }
        catch(RuntimeException e){throw new IllegalArgumentException("invalid evidence JSON",e);}
    }
    public static Verified verify(byte[] envelope,PublicKey key) {
        try {
            Map<String,Object> message=parse(envelope);require(message.keySet().equals(Set.of("payload","signature")),"invalid envelope fields");
            require(Arrays.equals(envelope,canonical(message)),"noncanonical envelope");
            require(message.get("payload") instanceof Map<?,?>,"payload required");
            @SuppressWarnings("unchecked") Map<String,Object> p=(Map<String,Object>)message.get("payload");validate(p);
            require(message.get("signature") instanceof String && ((String)message.get("signature")).matches("[0-9a-f]{128}"),"invalid signature encoding");
            require(keyId(key).equals(p.get("key_id")),"wrong key ID");Signature verifier=Signature.getInstance("Ed25519");verifier.initVerify(key);
            verifier.update(DOMAIN.getBytes(StandardCharsets.US_ASCII));verifier.update(canonical(p));
            require(verifier.verify(HexFormat.of().parseHex((String)message.get("signature"))),"signature rejected");return new Verified(p,envelope,digest(p));
        }catch(GeneralSecurityException e){throw new IllegalArgumentException("signature rejected",e);}
    }
    @SuppressWarnings("unchecked") static void validate(Map<String,Object> p) {
        Map<String,Object> definitions=(Map<String,Object>)SCHEMA.get("$defs");Object spec=definitions.get(p.get("type"));require(spec instanceof Map<?,?>,"unknown production message");
        validateValue(p,(Map<String,Object>)spec);
        if(p.get("type").equals("registration") || p.get("type").equals("registration-commit")){
            boolean recovery="RECOVERY".equals(p.get("maintenance_mode"));
            for(String field:List.of("operation_id","consumed_proof_digest","consumed_generation"))require(p.containsKey(field)==recovery,"invalid maintenance discriminator");
        }else{
            List<Map<String,Object>> items=(List<Map<String,Object>>)p.get("old_intents");
            require(items.isEmpty()=="EMPTY".equals(p.get("coverage")),"coverage mismatch");String prior="";Set<String> runs=new HashSet<>();
            for(Map<String,Object> item:items){String id=(String)item.get("intent_id");require(id.compareTo(prior)>0 && runs.add((String)item.get("run_id")),"unordered or duplicate intents");prior=id;require((item.get("command_hash")==null)=="RESERVED".equals(item.get("phase")),"phase command hash mismatch");}
            require(sha256(canonical(items)).equals(p.get("old_intent_set_hash")),"intent set hash mismatch");
            if(p.get("type").equals("fence-certificate"))require((p.get("fenced_app_incarnation")==null)=="stopped-current".equals(p.get("evidence_mode")),"nullable incarnation only stopped-current");
        }
    }
    @SuppressWarnings("unchecked") private static void validateValue(Object value,Map<String,Object> spec) {
        Object type=spec.get("type");if(type instanceof List<?> union){if(value==null){require(union.contains("null"),"null forbidden");return;}type="string";}
        if("object".equals(type)){
            require(value instanceof Map<?,?>,"object required");Map<String,Object> map=(Map<String,Object>)value,properties=(Map<String,Object>)spec.get("properties");
            require(properties.keySet().containsAll(map.keySet()) && map.keySet().containsAll((List<String>)spec.get("required")),"unknown or missing fields");
            map.forEach((k,v)->validateValue(v,(Map<String,Object>)properties.get(k)));
        }else if("array".equals(type)){
            require(value instanceof List<?>,"array required");List<?> list=(List<?>)value;require(list.size()>=((Number)spec.getOrDefault("minItems",0)).intValue() && list.size()<=((Number)spec.getOrDefault("maxItems",MAX_INTENTS)).intValue(),"array bound");
            for(Object item:list)validateValue(item,(Map<String,Object>)spec.get("items"));
        }else if("integer".equals(type)){
            require(value instanceof Integer || value instanceof Long,"integer required");long n=((Number)value).longValue();require(n>=((Number)spec.getOrDefault("minimum",0)).longValue(),"integer range");
        }else if("string".equals(type)){
            require(value instanceof String,"string required");String s=(String)value;require(!s.isEmpty() && s.length()<=512 && s.chars().allMatch(c->c<=127),"ASCII string bound");
            if(spec.containsKey("pattern"))require(s.matches((String)spec.get("pattern")),"string format");
        }else throw new IllegalArgumentException("unsupported schema type");
        if(spec.containsKey("const")){Object expected=spec.get("const");require(expected instanceof Number && value instanceof Number ? ((Number)expected).longValue()==((Number)value).longValue():Objects.equals(expected,value),"constant mismatch");}
        if(spec.containsKey("enum"))require(((List<?>)spec.get("enum")).contains(value),"enum mismatch");
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> schema(){
        try(var in=ContainerProofCodec.class.getResourceAsStream("/container/protocol-v2.schema.json")){if(in==null)throw new IllegalStateException("missing production schema");return JSON.readValue(in,Map.class);}
        catch(java.io.IOException e){throw new ExceptionInInitializerError(e);}
    }
    public static PublicKey readPublicKey(Path path) {
        try {
            String pem=new String(readFile(path,16384),StandardCharsets.US_ASCII).trim();
            require(pem.startsWith("-----BEGIN PUBLIC KEY-----") && pem.endsWith("-----END PUBLIC KEY-----"),"SPKI PEM required");
            String body=pem.substring(26,pem.length()-24).replaceAll("\\s","");require(body.matches("[A-Za-z0-9+/]+={0,2}"),"invalid PEM");
            PublicKey key=KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(body)));require(key.getEncoded().length==44,"Ed25519 SPKI required");return key;
        }catch(GeneralSecurityException e){throw new IllegalArgumentException("invalid trusted key",e);}
    }
    public static Verified readEvidence(Path root,String digest,PublicKey key) {
        require(hex(digest),"full evidence digest required");Verified v=verify(readFile(root.resolve(digest+".json"),MAX_EVIDENCE_BYTES),key);require(v.digest().equals(digest),"evidence filename digest mismatch");return v;
    }
    static byte[] readFile(Path input,int limit) {
        try {
            require(input.isAbsolute() && input.normalize().equals(input),"absolute normalized evidence path required");
            for(Path path=input;path!=null;path=path.getParent())require(!Files.isSymbolicLink(path),"symlink forbidden");
            BasicFileAttributes before=Files.readAttributes(input,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);require(before.isRegularFile() && before.size()>0 && before.size()<=limit,"unsafe file type/size");
            require(Files.getOwner(input,LinkOption.NOFOLLOW_LINKS).equals(Files.getOwner(input.getParent(),LinkOption.NOFOLLOW_LINKS)),"evidence owner mismatch");
            PosixFileAttributeView posix=Files.getFileAttributeView(input,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
            if(posix!=null){Set<PosixFilePermission> permissions=posix.readAttributes().permissions();require(!permissions.contains(PosixFilePermission.GROUP_WRITE) && !permissions.contains(PosixFilePermission.OTHERS_WRITE),"unsafe evidence permissions");}
            PosixFileAttributeView parent=Files.getFileAttributeView(input.getParent(),PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
            if(parent!=null){Set<PosixFilePermission> permissions=parent.readAttributes().permissions();require(!permissions.contains(PosixFilePermission.GROUP_WRITE) && !permissions.contains(PosixFilePermission.OTHERS_WRITE),"unsafe evidence directory permissions");}
            ByteBuffer buffer=ByteBuffer.allocate(limit+1);try(var channel=Files.newByteChannel(input,Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS))){while(buffer.hasRemaining() && channel.read(buffer)>=0){}}
            require(buffer.position()<=limit,"file grew beyond bound");BasicFileAttributes after=Files.readAttributes(input,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            require(Objects.equals(before.fileKey(),after.fileKey()) && before.size()==after.size() && before.lastModifiedTime().equals(after.lastModifiedTime()) && after.isRegularFile(),"evidence changed while read");
            return Arrays.copyOf(buffer.array(),buffer.position());
        }catch(java.io.IOException e){throw new IllegalArgumentException("trusted evidence unavailable",e);}
    }
}
