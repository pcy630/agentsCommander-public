package dev.agentsmaster.persistence.workflow.representation;

import java.util.Objects;

/** Valid strict-UTF-8 bytes Profile branch; {@link #representation()} is a constant. */
public record ValidUtf8Profile(DecodedProfileSnapshot value) implements ValidProfileValue {
    public ValidUtf8Profile {
        Objects.requireNonNull(value, "value");
    }

    @Override
    public String representation() {
        return FrozenWorkflowRepresentationDecoder.UTF8_JSON_V1;
    }
}
