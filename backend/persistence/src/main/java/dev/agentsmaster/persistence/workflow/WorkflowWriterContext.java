package dev.agentsmaster.persistence.workflow;

import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Immutable process-lifetime writer expectation. Bootstrap reads the stable installation identity,
 * never the gate being validated; bootstrap can write only JSONB at D/epoch 1. At a maintained
 * epoch the deployment must supply the approved Host, epoch and receipt from its startup input.
 */
public final class WorkflowWriterContext {
    public static final String DUAL_READER_FLOOR = "bytes-v1";
    private final UUID hostId; private final long expectedEpoch; private final String readerFloor;
    private final boolean bytesWrite;
    private final UUID expectedReceipt;

    private WorkflowWriterContext(UUID hostId,long expectedEpoch,String readerFloor,boolean bytesWrite,UUID expectedReceipt) {
        this.hostId=Objects.requireNonNull(hostId); this.readerFloor=Objects.requireNonNull(readerFloor);
        this.expectedReceipt=expectedReceipt;
        if(expectedEpoch<=0 || readerFloor.isBlank()) throw new IllegalArgumentException("invalid writer context");
        this.expectedEpoch=expectedEpoch; this.bytesWrite=bytesWrite;
    }
    /** Called once by server startup after schema readiness, never from a request handler. */
    public static WorkflowWriterContext bootstrap(JdbcTemplate jdbc) {
        UUID host=Objects.requireNonNull(Objects.requireNonNull(jdbc).queryForObject(
            "select host_id from wf_host_installation where singleton",UUID.class));
        return new WorkflowWriterContext(host,1,"legacy",false,null);
    }
    /**
     * Explicit startup pin for the current dual-reader product. This only verifies an already
     * committed gate receipt and does not create a transition or attest that older readers exited.
     */
    public static WorkflowWriterContext maintained(JdbcTemplate jdbc, UUID host, long epoch, UUID receipt,
                                                    String state, String readerFloor) {
        Objects.requireNonNull(jdbc);
        Objects.requireNonNull(receipt);
        boolean bytes = WorkflowFormatGateRepository.W.equals(state);
        if (epoch < 2 || (!bytes && !WorkflowFormatGateRepository.D.equals(state))
            || (!DUAL_READER_FLOOR.equals(readerFloor) && (bytes || !"legacy".equals(readerFloor)))) {
            throw new IllegalArgumentException("FORMAT_STARTUP_PIN_INVALID");
        }
        boolean matches = Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (
                select 1 from wf_projection_format_gate g
                join wf_host_installation h on h.singleton and h.host_id=g.host_id
                join wf_projection_format_receipt r on r.receipt_id=g.receipt_id and r.host_id=g.host_id
                  and r.writer_epoch=g.writer_epoch and r.to_state=g.state and r.reader_floor=g.reader_floor
                where g.singleton and g.host_id=? and g.writer_epoch=? and g.receipt_id=?
                  and g.state=? and g.reader_floor=? and (not g.bytes_may_exist or g.reader_floor=?)
            )
            """,Boolean.class, Objects.requireNonNull(host), epoch, receipt, state, readerFloor, DUAL_READER_FLOOR));
        if (!matches) throw new IllegalStateException("FORMAT_STARTUP_PIN_MISMATCH");
        return new WorkflowWriterContext(host,epoch,readerFloor,bytes,receipt);
    }

    /** Test construction bypasses production startup pin validation only. */
    static WorkflowWriterContext isolatedTest(UUID host,long epoch,String floor,boolean bytesWrite) {
        return new WorkflowWriterContext(host,epoch,floor,bytesWrite,null);
    }
    public UUID hostId() { return hostId; } public long expectedEpoch() { return expectedEpoch; }
    public String readerFloor() { return readerFloor; } public boolean bytesWrite() { return bytesWrite; }
    UUID expectedReceipt() { return expectedReceipt; }
}
