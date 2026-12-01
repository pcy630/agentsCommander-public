package dev.agentsmaster.persistence.workflow.representation;

/**
 * Internal success classification for an event decode. {@code payloadFormat()} and
 * {@code payloadEntityKind()} are constant implementations that describe the verified branch; they
 * are not read back from untrusted content.
 */
public sealed interface ValidEventValue permits ValidJsonbEvent, ValidProfileUtf8Event {
    DecodedWorkflowEvent value();

    String payloadFormat();

    String payloadEntityKind();
}
