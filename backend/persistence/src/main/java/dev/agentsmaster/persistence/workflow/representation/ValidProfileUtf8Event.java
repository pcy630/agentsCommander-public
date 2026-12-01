package dev.agentsmaster.persistence.workflow.representation;

import java.util.Objects;

/** Valid strict-UTF-8 bytes event branch; only a complete PROFILE entity is representable here. */
public record ValidProfileUtf8Event(DecodedWorkflowEvent value) implements ValidEventValue {
    public ValidProfileUtf8Event {
        Objects.requireNonNull(value, "value");
        if (!"PROFILE".equals(value.entity().kind())) {
            throw new IllegalArgumentException("bytes event value must be PROFILE");
        }
    }

    @Override
    public String payloadFormat() {
        return FrozenWorkflowRepresentationDecoder.UTF8_JSON_V1;
    }

    @Override
    public String payloadEntityKind() {
        return "PROFILE";
    }
}
