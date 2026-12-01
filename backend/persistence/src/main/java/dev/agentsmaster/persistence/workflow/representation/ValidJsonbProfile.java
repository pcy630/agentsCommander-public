package dev.agentsmaster.persistence.workflow.representation;

import java.util.Objects;

/** Valid legacy JSONB Profile branch; {@link #representation()} is a constant. */
public record ValidJsonbProfile(DecodedProfileSnapshot value) implements ValidProfileValue {
    public ValidJsonbProfile {
        Objects.requireNonNull(value, "value");
    }

    @Override
    public String representation() {
        return FrozenWorkflowRepresentationDecoder.JSONB_V1;
    }
}
