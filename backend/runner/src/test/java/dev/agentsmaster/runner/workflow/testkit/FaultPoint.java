package dev.agentsmaster.runner.workflow.testkit;

/**
 * Candidate test-only fault locations, not a product contract.
 *
 * <p>Names are deliberately tied to the design's T1-T6 boundaries plus the driver, supervisor and
 * claim/stop edges. The final names must be mapped onto BE-002's frozen lifecycle names; this enum is
 * only the coordinate system a test uses to say where it stopped a scenario.
 */
public enum FaultPoint {
    // T1 command admission / receipt
    T1_BEFORE_COMMIT,
    T1_AFTER_COMMIT,

    // T2 stable run admission and attempt_turn link
    T2_BEFORE_RUN_ADMIT,
    T2_AFTER_RUN_ADMIT_BEFORE_LINK,
    T2_AFTER_LINK,

    // T3 durable send intent and the real native write
    T3_BEFORE_SEND_INTENT,
    T3_AFTER_SEND_INTENT_BEFORE_WRITE,

    // T4 native evidence, before/after the DB acknowledgement
    T4_AFTER_NATIVE_WRITE_BEFORE_EVIDENCE,
    T4_AFTER_EVIDENCE_BEFORE_ACK_COMMIT,

    // T5 business report/receipt
    T5_BEFORE_RECEIPT_COMMIT,
    T5_AFTER_RECEIPT_COMMIT,

    // T6 terminal effect bridge
    T6_TERMINAL_BEFORE_EFFECT,
    T6_AFTER_EFFECT_BEFORE_CONSUMER,

    // queue claim, including the race with settlement/stop
    CLAIM_BEFORE_ENTER,
    CLAIM_AFTER_TABLE_LOCK,
    CLAIM_CANDIDATE_READ,
    CLAIM_BEFORE_RESERVATION_LOCK,
    CLAIM_AFTER_RESERVATION_VALIDATE,
    CLAIM_BEFORE_RUNNING_UPDATE,
    CLAIM_AFTER_RUNNING_UPDATE_BEFORE_CONSUME,
    CLAIM_AFTER_CONSUME_BEFORE_COMMIT,
    CLAIM_AFTER_COMMIT,

    // user stop path
    STOP_BEFORE_REQUEST,
    STOP_AFTER_REQUEST_BEFORE_SUPERVISOR,
    STOP_SUPERVISOR_RETURNED,
    STOP_AFTER_SETTLE,

    // protocol driver edges
    DRIVER_SUBMIT_ENTERED,
    DRIVER_BEFORE_WRITE,
    DRIVER_AFTER_WRITE,
    DRIVER_BEFORE_SUBMIT_RETURN,
    DRIVER_TERMINAL_BEFORE_PUBLISH,
    DRIVER_TERMINAL_AFTER_PUBLISH,
    DRIVER_ANSWER_BEFORE_WRITE,
    DRIVER_ANSWER_AFTER_WRITE,
    DRIVER_INTERRUPT_ENTERED,
    DRIVER_INTERRUPT_RETURNED,

    // OS supervisor edges
    SUPERVISOR_LAUNCH_ENTERED,
    SUPERVISOR_LAUNCH_ACCEPTED,
    SUPERVISOR_STOP_ENTERED,
    SUPERVISOR_STOP_RETURNED,
    SUPERVISOR_RELEASE;

    /**
     * The single source of truth for DROP support.
     *
     * <p>Only a seam whose consumer actually checks the returned DROP decision may advertise it.
     * Arming DROP anywhere else is a test bug, not a silent pass; {@link FaultController#arm} rejects it.
     */
    public boolean supportsDrop() {
        return this == DRIVER_TERMINAL_BEFORE_PUBLISH;
    }
}
