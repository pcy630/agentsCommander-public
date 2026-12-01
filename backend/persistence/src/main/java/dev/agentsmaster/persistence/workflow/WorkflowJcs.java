package dev.agentsmaster.persistence.workflow;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** RFC 8785 canonical JSON for an I-JSON input, including ECMAScript number rendering. */
public final class WorkflowJcs {
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private WorkflowJcs() { }

    public static JsonNode parse(byte[] bytes) {
        return parse(bytes,65536);
    }
    static JsonNode parse(byte[] bytes,int maxBytes){
        if(bytes==null||bytes.length==0||bytes.length>maxBytes)throw new IllegalArgumentException("invalid JSON size");return JSON.readTree(bytes);
    }
    public static String canonical(JsonNode node) {
        StringBuilder output = new StringBuilder();
        append(output, node);
        return output.toString();
    }
    public static String digest(JsonNode node) { return digestText(canonical(node)); }
    public static String digestText(String text) {
        try { return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static void append(StringBuilder out, JsonNode node) {
        if (node == null || node.isNull()) { out.append("null"); return; }
        if (node.isObject()) {
            out.append('{'); var keys = new ArrayList<>(node.propertyNames()); keys.sort(String::compareTo);
            boolean first=true;
            for (String key : keys) { if (!first) out.append(','); first=false; string(out,key); out.append(':'); append(out,node.get(key)); }
            out.append('}'); return;
        }
        if (node.isArray()) {
            out.append('['); boolean first=true;
            for (JsonNode item : node) { if (!first) out.append(','); first=false; append(out,item); }
            out.append(']'); return;
        }
        if (node.isString()) { string(out,node.asString()); return; }
        if (node.isBoolean()) { out.append(node.asBoolean() ? "true" : "false"); return; }
        if (node.isNumber()) {
            double numeric;
            try { numeric=node.asDouble(); }
            catch (RuntimeException outOfRange) { throw new IllegalArgumentException("non-finite number",outOfRange); }
            out.append(number(numeric)); return;
        }
        throw new IllegalArgumentException("unsupported JSON value");
    }
    private static void string(StringBuilder out, String value) {
        out.append('"');
        for (int i=0; i<value.length(); i++) {
            char c=value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i+1>=value.length() || !Character.isLowSurrogate(value.charAt(i+1))) throw new IllegalArgumentException("unpaired Unicode surrogate");
                out.append(c).append(value.charAt(++i)); continue;
            }
            if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("unpaired Unicode surrogate");
            switch(c) {
                case '"' -> out.append("\\\""); case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b"); case '\t' -> out.append("\\t"); case '\n' -> out.append("\\n");
                case '\f' -> out.append("\\f"); case '\r' -> out.append("\\r");
                default -> { if (c < 0x20) { out.append("\\u00"); out.append(Character.forDigit(c >>> 4,16)); out.append(Character.forDigit(c & 15,16)); }
                    else out.append(c); }
            }
        }
        out.append('"');
    }
    /** Find the shortest round-tripping decimal, then apply ECMAScript's fixed/exponent thresholds. */
    public static String number(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("non-finite number");
        if (value==0) return "0";
        boolean negative=value<0; double magnitude=Math.abs(value);
        BigDecimal exact=new BigDecimal(magnitude), best=null;
        for (int digits=1; digits<=17 && best==null; digits++) {
            BigDecimal low=exact.round(new MathContext(digits,RoundingMode.FLOOR)).stripTrailingZeros();
            BigDecimal high=exact.round(new MathContext(digits,RoundingMode.CEILING)).stripTrailingZeros();
            boolean lo=Double.doubleToLongBits(Double.parseDouble(low.toString())) == Double.doubleToLongBits(magnitude);
            boolean hi=Double.doubleToLongBits(Double.parseDouble(high.toString())) == Double.doubleToLongBits(magnitude);
            if (lo && hi) {
                int distance=exact.subtract(low).abs().compareTo(exact.subtract(high).abs());
                if (distance<0) best=low; else if (distance>0) best=high;
                else best=low.unscaledValue().abs().testBit(0) ? high : low;
            } else if (lo) best=low; else if (hi) best=high;
        }
        if (best==null) throw new IllegalArgumentException("cannot render JSON number");
        String digits=best.unscaledValue().abs().toString(); int n=digits.length()-best.scale();
        String result;
        if (n>0 && n<=21) result = digits.length()<=n ? digits + "0".repeat(n-digits.length())
            : digits.substring(0,n)+"."+digits.substring(n);
        else if (n<=0 && n> -6) result="0."+"0".repeat(-n)+digits;
        else result=digits.substring(0,1)+(digits.length()>1 ? "."+digits.substring(1) : "")+"e"+(n-1>=0 ? "+" : "")+(n-1);
        return negative ? "-"+result : result;
    }
}
