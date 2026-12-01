package dev.agentsmaster.persistence.workflow.representation;

/**
 * Single shared raw-row decoder entry for journal, reader and C2 command consumers.
 *
 * <p>The expected scope comes from the caller's same repeatable-read snapshot or same locked
 * transaction workflow row; it is never derived from the raw envelope or a client request. The entry
 * validates raw shape/branch/kind/hash/UTF-8/JSON/frozen-schema/envelope identity before a typed value
 * exists, so no caller re-implements those predicates.
 */
public interface WorkflowRepresentationDecoder {
    ProfileDecodeResult decodeProfile(RawProfileStorageRow raw, ExpectedWorkflowScope scope);

    EventDecodeResult decodeEvent(RawEventStorageRow raw, ExpectedWorkflowScope scope);
}
