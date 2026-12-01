package dev.agentsmaster.runtime.process;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ContainerHelperProtocolTest {
    private static final String TOKEN = "c".repeat(64);
    private static final Map<String, Object> BINDING = Map.ofEntries(
        Map.entry("installation_id", "installation"), Map.entry("deployment_id", "deployment"),
        Map.entry("storage_id", "storage"), Map.entry("restore_epoch", "restore"),
        Map.entry("incarnation", "incarnation"), Map.entry("intent_id", "intent"),
        Map.entry("execution_id", "catalog-test"), Map.entry("registration_digest", "a".repeat(64)),
        Map.entry("epoch", 1), Map.entry("command_hash", "b".repeat(64)));

    @Test void malformedUnicodeIsRejectedBeforeLossyUtf8CanChangeIntent() {
        assertThrows(IllegalArgumentException.class, () -> ContainerHelperProtocol.canonical("\ud800"));
        assertThrows(IllegalArgumentException.class, () -> ContainerHelperProtocol.canonical("\udc00"));
        assertEquals("\"\\ud83d\\ude03\"", new String(ContainerHelperProtocol.canonical("😃"), StandardCharsets.US_ASCII));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void authenticatedNonceBindingSequenceAndProofAreAllRequired() throws Exception {
        for (String defect : new String[]{"mac", "nonce", "binding", "sequence", "proof", "duplicate", "oversized", "unterminated"}) {
            Path directory = privateTemporary();
            Path socket = directory.resolve("s");
            try (var executor = Executors.newSingleThreadExecutor(); var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
                server.bind(UnixDomainSocketAddress.of(socket));
                Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"));
                var response = executor.submit(() -> {
                    try (var client = server.accept()) {
                        var raw = new ByteArrayOutputStream();
                        var one = ByteBuffer.allocate(1);
                        while (true) {
                            if (client.read(one) < 0) throw new IOException("request closed");
                            one.flip();
                            byte value = one.get();
                            one.clear();
                            if (value == '\n') break;
                            raw.write(value);
                        }
                        @SuppressWarnings("unchecked") Map<String, Object> envelope = new ObjectMapper().readValue(raw.toByteArray(), Map.class);
                        @SuppressWarnings("unchecked") Map<String, Object> request = (Map<String, Object>)envelope.get("payload");
                        var result = validResult(request);
                        switch (defect) {
                            case "nonce" -> result.put("nonce", "0".repeat(64));
                            case "binding" -> result.put("binding", Map.of("epoch", 2));
                            case "sequence" -> result.put("sequence", 99);
                            case "proof" -> result.put("proof", "waitpid-ECHILD");
                            default -> { }
                        }
                        byte[] bytes = ContainerHelperProtocol.canonical(Map.of("payload", result, "mac", defect.equals("mac") ? "0".repeat(64) : sign(result)));
                        if (defect.equals("duplicate")) bytes = "{\"payload\":{},\"payload\":{},\"mac\":\"\"}".getBytes(StandardCharsets.US_ASCII);
                        if (defect.equals("oversized")) { bytes = new byte[16_385]; Arrays.fill(bytes, (byte)'x'); }
                        var output = ByteBuffer.allocate(bytes.length + (defect.equals("unterminated") ? 0 : 1)).put(bytes);
                        if (!defect.equals("unterminated")) output.put((byte)'\n');
                        output.flip();
                        while (output.hasRemaining()) client.write(output);
                        return null;
                    }
                });
                var session = new ContainerHelperProtocol.Session(socket, BINDING, TOKEN);
                assertThrows(IOException.class, () -> session.request("status", null, 0), defect);
                response.get(4, TimeUnit.SECONDS);
            } finally { Files.deleteIfExists(socket); Files.deleteIfExists(directory); }
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void replacedSocketCannotReusePreviouslyAuthenticatedSession() throws Exception {
        Path directory = privateTemporary();
        Path socket = directory.resolve("s");
        try (var executor = Executors.newSingleThreadExecutor(); var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"));
            var response = executor.submit(() -> {
                try (var client = server.accept()) {
                    var input = java.nio.channels.Channels.newInputStream(client);
                    var raw = new ByteArrayOutputStream();
                    int value;
                    while ((value = input.read()) != '\n') { if (value < 0) throw new IOException("request closed"); raw.write(value); }
                    @SuppressWarnings("unchecked") Map<String, Object> envelope = new ObjectMapper().readValue(raw.toByteArray(), Map.class);
                    @SuppressWarnings("unchecked") Map<String, Object> request = (Map<String, Object>)envelope.get("payload");
                    Map<String, Object> result = validResult(request);
                    byte[] bytes = ContainerHelperProtocol.canonical(Map.of("payload", result, "mac", sign(result)));
                    var output = ByteBuffer.allocate(bytes.length + 1).put(bytes).put((byte)'\n').flip();
                    while (output.hasRemaining()) client.write(output);
                    return null;
                }
            });
            var session = new ContainerHelperProtocol.Session(socket, BINDING, TOKEN);
            assertFalse(session.request("status", null, 0).confirmed());
            response.get(4, TimeUnit.SECONDS);
            Files.move(socket, directory.resolve("old"));
            try (var replacement = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
                replacement.bind(UnixDomainSocketAddress.of(socket));
                Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"));
                assertThrows(IOException.class, () -> session.request("stop", null, 1));
            }
        } finally {
            Files.deleteIfExists(socket); Files.deleteIfExists(directory.resolve("old")); Files.deleteIfExists(directory);
        }
    }

    private static Path privateTemporary() throws IOException {
        return Files.createTempDirectory(Path.of("/tmp"), "t18p-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }
    private static Map<String, Object> validResult(Map<String, Object> request) {
        var result = new LinkedHashMap<String, Object>();
        result.put("protocol", 2); result.put("binding", BINDING); result.put("sequence", request.get("sequence"));
        result.put("nonce", request.get("nonce")); result.put("state", "RUNNING"); result.put("no_children", false);
        result.put("proof", null); result.put("root_pid", 123); result.put("root_exit_code", null);
        result.put("root_started_at_ms", 1); result.put("root_ended_at_ms", null); result.put("reaped_count", 0);
        result.put("method", null); result.put("reason", null);
        return result;
    }
    private static String sign(Map<String, Object> payload) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(HexFormat.of().parseHex(TOKEN), "HmacSHA256"));
        mac.update("agentsmaster-container-helper-v2\n".getBytes(StandardCharsets.US_ASCII));
        return HexFormat.of().formatHex(mac.doFinal(ContainerHelperProtocol.canonical(payload)));
    }
}
