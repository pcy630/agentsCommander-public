package dev.agentsmaster.web;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * The control split is a contract, not an implementation detail: an operator command must never
 * construct Spring, start the queue or take the deployment lock, and its stdout must stay a single
 * bounded JSON even when it refuses.
 */
class ContainerEarlyDispatchTest {

    @Test void containerControlRefusalIsOneJsonLineAndNeedsNoApplicationContext() {
        PrintStream original = System.out;
        var captured = new ByteArrayOutputStream();
        int code;
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.US_ASCII));
            // Missing arguments: the command is recognized and refused, before any Spring work.
            code = AgentWorkbenchApplication.dispatchMaintenance(new String[]{"--container-control"});
        } finally {
            System.setOut(original);
        }
        String output = captured.toString(StandardCharsets.US_ASCII).strip();
        assertEquals(2, code, "a refused control command must exit non-zero");
        assertEquals(1, output.lines().count(), "stdout carries exactly one JSON document: " + output);
        assertTrue(output.startsWith("{") && output.endsWith("}"), output);
        assertTrue(output.contains("\"result\":\"REFUSED\"") && output.contains("\"reason\":\""),
            "refusal must be the bounded control JSON, not a stack trace: " + output);
    }

    @Test void installInitIsDispatchedBeforeAnySpringWork() {
        PrintStream original = System.out;
        var captured = new ByteArrayOutputStream();
        int code;
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.US_ASCII));
            code = AgentWorkbenchApplication.dispatchMaintenance(new String[]{"--container-install-init"});
        } finally {
            System.setOut(original);
        }
        String output = captured.toString(StandardCharsets.US_ASCII).strip();
        assertEquals(2, code);
        assertEquals(1, output.lines().count());
        assertTrue(output.contains("\"result\":\"REFUSED\""), output);
    }

    @Test void ordinaryArgumentsKeepTheApplicationStartPath() {
        assertEquals(-1, AgentWorkbenchApplication.dispatchMaintenance(new String[0]));
        assertEquals(-1, AgentWorkbenchApplication.dispatchMaintenance(new String[]{"--server.port=0"}));
        assertEquals(-1, AgentWorkbenchApplication.dispatchMaintenance(new String[]{"--spring.profiles.active=dev"}));
    }
}
