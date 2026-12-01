package dev.agentsmaster.runner.workflow.testkit;

import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.AgentSignalSink;
import dev.agentsmaster.adapter_api.driver.DriverSignal;
import dev.agentsmaster.runtime.RuntimeIo;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import tools.jackson.databind.JsonNode;

/** Small shared doubles for the BE-003 fixture tests; no production code depends on this file. */
final class TestSupport {

    private TestSupport() { }

    static final class RecordingSink implements AgentSignalSink {
        private final List<DriverSignal> received = new CopyOnWriteArrayList<>();

        @Override public void accept(DriverSignal signal) { received.add(signal); }

        List<DriverSignal> signals() { return List.copyOf(received); }

        List<AgentSignalType> types() {
            return received.stream()
                .filter(DriverSignal.Signal.class::isInstance)
                .map(DriverSignal.Signal.class::cast)
                .map(DriverSignal.Signal::signal)
                .map(signal -> signal.type())
                .toList();
        }

        JsonNode lastPayload(AgentSignalType type) {
            for (int index = received.size() - 1; index >= 0; index--) {
                if (received.get(index) instanceof DriverSignal.Signal signal
                    && signal.signal().type() == type) return signal.signal().payload();
            }
            throw new AssertionError("no signal of type " + type);
        }
    }

    static final class NullIo implements RuntimeIo {
        private final OutputStream stdin = new ByteArrayOutputStream();
        private final InputStream empty = new ByteArrayInputStream(new byte[0]);

        @Override public OutputStream stdin() { return stdin; }
        @Override public InputStream stdout() { return empty; }
        @Override public InputStream stderr() { return empty; }
        @Override public boolean outputUntruncated() { return true; }
    }
}
