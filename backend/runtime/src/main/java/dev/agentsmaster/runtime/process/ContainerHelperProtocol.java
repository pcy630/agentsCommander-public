package dev.agentsmaster.runtime.process;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import jdk.net.ExtendedSocketOptions;
import tools.jackson.databind.ObjectMapper;

/** Private helper v2 transport; tokens and launch values exist only in memory. */
final class ContainerHelperProtocol {
    static final int MAX_FRAME = 1_048_576;
    static final int MAX_CONTROL = 16_384;
    private static final byte[] DOMAIN = "agentsmaster-container-helper-v2\n".getBytes(StandardCharsets.US_ASCII);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> RESULT_FIELDS = Set.of("protocol", "binding", "sequence", "nonce", "state",
        "no_children", "proof", "root_pid", "root_exit_code", "root_started_at_ms", "root_ended_at_ms",
        "reaped_count", "method", "reason");

    static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /** Python ensure_ascii=True, sorted Unicode keys, compact separators. No lossy UTF-8 replacement. */
    static byte[] canonical(Object value) {
        var output = new StringBuilder();
        encode(value, output);
        return output.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static void encode(Object value, StringBuilder output) {
        if (value == null) { output.append("null"); return; }
        if (value instanceof Boolean || value instanceof Integer || value instanceof Long) { output.append(value); return; }
        if (value instanceof String text) { quote(text, output); return; }
        if (value instanceof Map<?, ?> map) {
            var keys = new ArrayList<String>();
            for (Object key : map.keySet()) {
                if (!(key instanceof String text)) throw new IllegalArgumentException("helper object key must be text");
                keys.add(text);
            }
            keys.sort((a, b) -> Arrays.compareUnsigned(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)));
            output.append('{');
            boolean first = true;
            for (String key : keys) {
                if (!first) output.append(',');
                first = false;
                quote(key, output);
                output.append(':');
                encode(map.get(key), output);
            }
            output.append('}');
            return;
        }
        if (value instanceof List<?> list) {
            output.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) output.append(',');
                encode(list.get(i), output);
            }
            output.append(']');
            return;
        }
        throw new IllegalArgumentException("unsupported helper JSON value");
    }

    private static void quote(String text, StringBuilder output) {
        output.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1)))
                    throw new IllegalArgumentException("unpaired UTF-16 surrogate");
            } else if (Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(text.charAt(i - 1))))
                throw new IllegalArgumentException("unpaired UTF-16 surrogate");
            switch (c) {
                case '"' -> output.append("\\\"");
                case '\\' -> output.append("\\\\");
                case '\b' -> output.append("\\b");
                case '\f' -> output.append("\\f");
                case '\n' -> output.append("\\n");
                case '\r' -> output.append("\\r");
                case '\t' -> output.append("\\t");
                default -> {
                    if (c < 32 || c > 126) {
                        output.append("\\u");
                        String hex = Integer.toHexString(c);
                        output.append("0".repeat(4 - hex.length())).append(hex);
                    } else output.append(c);
                }
            }
        }
        output.append('"');
    }

    private static String mac(String token, Map<String, Object> payload) {
        try {
            var signer = Mac.getInstance("HmacSHA256");
            signer.init(new SecretKeySpec(HexFormat.of().parseHex(token), "HmacSHA256"));
            signer.update(DOMAIN);
            return HexFormat.of().formatHex(signer.doFinal(canonical(payload)));
        } catch (GeneralSecurityException unavailable) { throw new IllegalStateException("HMAC-SHA256 unavailable", unavailable); }
    }

    static final class Session {
        private final Path socket;
        private final Map<String, Object> binding;
        private final String token;
        private Object socketKey;
        private long sequence;

        Session(Path socket, Map<String, Object> binding, String token) {
            this.socket = socket;
            this.binding = Map.copyOf(binding);
            this.token = token;
        }

        synchronized Result request(String action, Map<String, Object> launch, int timeoutMillis) throws IOException {
            if (timeoutMillis < 0 || timeoutMillis > 30_000 || sequence == Long.MAX_VALUE)
                throw new IOException("invalid helper request limits");
            String nonce = randomToken();
            long current = sequence++;
            var payload = new LinkedHashMap<String, Object>();
            payload.put("protocol", 2);
            payload.put("binding", binding);
            payload.put("sequence", current);
            payload.put("nonce", nonce);
            payload.put("action", action);
            payload.put("timeout_ms", timeoutMillis);
            payload.put("launch", launch);
            byte[] encoded = canonical(Map.of("payload", payload, "token", token, "mac", mac(token, payload)));
            if (encoded.length + 1 > (action.equals("bootstrap") ? MAX_FRAME : MAX_CONTROL))
                throw new IOException("oversized helper request");
            byte[] response = exchange(encoded, timeoutMillis + 2_500);
            Map<String, Object> envelope;
            try {
                @SuppressWarnings("unchecked") Map<String, Object> parsed = JSON.readValue(response, Map.class);
                envelope = parsed;
                if (!Arrays.equals(canonical(envelope), response) || !envelope.keySet().equals(Set.of("payload", "mac")))
                    throw new IOException("noncanonical helper response");
                if (!(envelope.get("payload") instanceof Map<?, ?>)) throw new IOException("missing helper payload");
                @SuppressWarnings("unchecked") Map<String, Object> result = (Map<String, Object>) envelope.get("payload");
                String signature = envelope.get("mac") instanceof String text ? text : "";
                if (!signature.matches("[0-9a-f]{64}") || !MessageDigest.isEqual(signature.getBytes(StandardCharsets.US_ASCII), mac(token, result).getBytes(StandardCharsets.US_ASCII)))
                    throw new IOException("helper authentication failed");
                validateResult(result, current, nonce);
                return new Result(result, response);
            } catch (IOException error) { throw error; }
              catch (RuntimeException malformed) { throw new IOException("malformed helper response", malformed); }
        }

        private void validateResult(Map<String, Object> result, long current, String nonce) throws IOException {
            if (!result.keySet().equals(RESULT_FIELDS) || number(result.get("protocol")) != 2
                || number(result.get("sequence")) != current || !nonce.equals(result.get("nonce"))
                || !Arrays.equals(canonical(binding), canonical(result.get("binding"))))
                throw new IOException("helper response binding mismatch");
            if (!(result.get("no_children") instanceof Boolean) || !(result.get("state") instanceof String state)
                || !Set.of("WAITING", "RUNNING", "UNCONFIRMED", "CONFIRMED").contains(state))
                throw new IOException("invalid helper state");
            nullableNumber(result.get("root_pid"), 1, Long.MAX_VALUE);
            nullableNumber(result.get("root_exit_code"), -255, 255);
            nullableNumber(result.get("root_started_at_ms"), 0, Long.MAX_VALUE);
            nullableNumber(result.get("root_ended_at_ms"), 0, Long.MAX_VALUE);
            if (number(result.get("reaped_count")) < 0) throw new IOException("invalid helper reap count");
            Object reason = result.get("reason");
            if (reason != null && (!(reason instanceof String text) || text.length() > 256))
                throw new IOException("invalid helper reason");
            boolean confirmed = Boolean.TRUE.equals(result.get("no_children"));
            if (confirmed != state.equals("CONFIRMED")) throw new IOException("inconsistent helper confirmation");
            if (confirmed) {
                if (!"waitpid-ECHILD".equals(result.get("proof")) || reason != null
                    || !(result.get("method") instanceof String method)
                    || !Set.of("ALREADY_EXITED", "TERMINATE", "FORCE_KILL").contains(method)
                    || (result.get("root_pid") != null && result.get("root_exit_code") == null))
                    throw new IOException("invalid helper empty-tree proof");
            } else if (result.get("proof") != null || result.get("method") != null)
                throw new IOException("unconfirmed helper supplied proof");
        }

        private byte[] exchange(byte[] request, int timeoutMillis) throws IOException {
            verifySocket();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX); var selector = Selector.open()) {
                channel.configureBlocking(false);
                if (!channel.connect(UnixDomainSocketAddress.of(socket))) {
                    channel.register(selector, SelectionKey.OP_CONNECT);
                    while (!channel.finishConnect()) await(selector, deadline);
                }
                var peer = channel.getOption(ExtendedSocketOptions.SO_PEERCRED);
                if (!peer.user().equals(Files.getOwner(socket, LinkOption.NOFOLLOW_LINKS)))
                    throw new IOException("helper peer UID mismatch");
                verifySocket();
                channel.register(selector, SelectionKey.OP_WRITE);
                ByteBuffer bytes = ByteBuffer.allocate(request.length + 1).put(request).put((byte)'\n').flip();
                while (bytes.hasRemaining()) {
                    if (channel.write(bytes) == 0) await(selector, deadline);
                    if (System.nanoTime() >= deadline) throw new IOException("helper write timeout");
                }
                channel.register(selector, SelectionKey.OP_READ);
                var result = new ByteArrayOutputStream();
                ByteBuffer buffer = ByteBuffer.allocate(MAX_CONTROL + 1);
                while (true) {
                    int count = channel.read(buffer);
                    if (count < 0) throw new IOException("helper channel closed without response");
                    if (count == 0) { await(selector, deadline); continue; }
                    buffer.flip();
                    while (buffer.hasRemaining()) {
                        byte value = buffer.get();
                        if (value == '\n') {
                            if (buffer.hasRemaining()) throw new IOException("trailing helper data");
                            verifySocket();
                            return result.toByteArray();
                        }
                        if (value < 0 || result.size() >= MAX_CONTROL - 1) throw new IOException("invalid helper frame bounds");
                        result.write(value);
                    }
                    buffer.clear();
                }
            } catch (UnsupportedOperationException unsupported) { throw new IOException("Unix peer authentication unavailable", unsupported); }
        }

        private void verifySocket() throws IOException {
            var attributes = Files.readAttributes(socket, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            int mode = (int) Files.getAttribute(socket, "unix:mode", LinkOption.NOFOLLOW_LINKS);
            int owner = (int) Files.getAttribute(socket, "unix:uid", LinkOption.NOFOLLOW_LINKS);
            int current = (int) Files.getAttribute(Path.of("/proc/self"), "unix:uid");
            if (attributes.isSymbolicLink() || (mode & 0170000) != 0140000 || (mode & 0777) != 0600 || owner != current || attributes.fileKey() == null)
                throw new IOException("unsafe helper socket");
            if (socketKey == null) socketKey = attributes.fileKey();
            else if (!socketKey.equals(attributes.fileKey())) throw new IOException("helper socket replaced");
        }

        private static void await(Selector selector, long deadline) throws IOException {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("helper request interrupted");
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new IOException("helper control timeout");
            selector.select(Math.max(1, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining)));
            selector.selectedKeys().clear();
        }
    }

    private static long number(Object value) throws IOException {
        if (!(value instanceof Integer || value instanceof Long)) throw new IOException("helper integer required");
        return ((Number)value).longValue();
    }
    private static void nullableNumber(Object value, long minimum, long maximum) throws IOException {
        if (value != null && (number(value) < minimum || number(value) > maximum)) throw new IOException("helper observation outside bounds");
    }
    record Result(Map<String, Object> payload, byte[] evidence) {
        Result { payload = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(payload)); evidence = evidence.clone(); }
        @Override public byte[] evidence() { return evidence.clone(); }
        boolean confirmed() { return Boolean.TRUE.equals(payload.get("no_children")); }
        Integer exitCode() { return payload.get("root_exit_code") instanceof Number value ? value.intValue() : null; }
        java.time.Instant observed(String field) { return payload.get(field) instanceof Number value ? java.time.Instant.ofEpochMilli(value.longValue()) : null; }
    }
}
