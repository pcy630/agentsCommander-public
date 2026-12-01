package dev.agentsmaster.runner.catalog;

import dev.agentsmaster.runtime.process.LaunchRefusedException;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/** Public discovery errors are reconstructed from a small vocabulary, never copied from arbitrary failures. */
final class CatalogFailures {
    private static final String FALLBACK = "catalog_discovery_failed";
    private static final Set<String> FIXED = Set.of(
        FALLBACK, "catalog_discovery_busy", "catalog_discovery_timed_out", "catalog_discovery_cancelled",
        "catalog_discovery_stop_unconfirmed", "catalog_stop_unconfirmed", "catalog_not_reported",
        "project_directory_missing", "provider_not_installed", "provider_launch_failed",
        "provider_handshake_failed", "execution_admission_blocked", "execution_admission_unavailable",
        "cli_not_logged_in", "protocol_validation_failed");
    private static final Set<String> IO_TYPES = Set.of(
        "IOException", "EOFException", "FileNotFoundException", "InterruptedIOException",
        "ClosedChannelException", "AsynchronousCloseException", "ClosedByInterruptException",
        "SocketException", "SocketTimeoutException");

    private CatalogFailures() {}

    static String reason(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException)
                && failure.getCause() != null && failure.getCause() != failure) failure = failure.getCause();
        if (failure == null) return FALLBACK;
        if (failure instanceof LaunchRefusedException refused && refused.reason() != null) {
            return switch (refused.reason()) {
                case EXECUTABLE_MISSING -> "provider_not_installed";
                case ADMISSION_BLOCKED -> "execution_admission_blocked";
                case INVALID_LAUNCH_CONFIGURATION -> "provider_launch_failed";
            };
        }
        if (failure instanceof java.io.IOException) return "local_io_error:IOException";
        if (failure instanceof java.util.concurrent.TimeoutException) return "catalog_discovery_timed_out";
        String message = failure.getMessage();
        if (message == null) return FALLBACK;
        if (FIXED.contains(message)) return message;
        if (message.equals("protocol_validation_failed: the agent did not answer protocolVersion 1 as an integer"))
            return "protocol_validation_failed";
        // These grammars match the entire message. No free-text suffix, class name or nested cause is exposed.
        if (message.startsWith("native_rpc_error:")) {
            String number = message.substring("native_rpc_error:".length());
            if (number.matches("-?(0|[1-9][0-9]{0,9})")) {
                try { return "native_rpc_error:" + Integer.parseInt(number); }
                catch (NumberFormatException outsideIntRange) { return FALLBACK; }
            }
        }
        String local = message.startsWith("ACP frame was not written: ")
            ? message.substring("ACP frame was not written: ".length()) : message;
        if (local.startsWith("local_io_error:")) {
            String type = local.substring("local_io_error:".length());
            if (IO_TYPES.contains(type)) return "local_io_error:" + type;
        }
        return FALLBACK;
    }
}
