package dev.agentsmaster.persistence.workflow.representation;

import java.util.Objects;

/** Valid JSONB event branch. A JSONB event has no bytes entity-kind column by definition. */
public record ValidJsonbEvent(DecodedWorkflowEvent value) implements ValidEventValue {
    public ValidJsonbEvent {
        Objects.requireNonNull(value, "value");
    }

    @Override
    public String payloadFormat() {
        return FrozenWorkflowRepresentationDecoder.JSONB_V1;
    }

    @Override
    public String payloadEntityKind() {
        return null;
    }
}
