package dev.agentsmaster.persistence.container;

import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Durable process facts only; logical task settlement belongs to the runner. */
public interface ContainerExecutionGate {
    enum Kind { BUSINESS, CATALOG }
    enum Phase { RESERVED, UNCERTAIN, RUNNING, STOP_CONFIRMED, NEVER_SUBMITTED }
    enum StopBasis { HELPER_ECHILD, HOST_CERTIFICATE, NEVER_SUBMITTED }
    record LocalBinding(String installationId, String deploymentId, String storageId,
                        String restoreEpoch, String incarnation) {}
    record Admission(boolean allowed, String reason, long epoch, long revision) {
        /**
         * The reasons that are a confirmed refusal rather than an unreadable state. {@code UNKNOWN} is
         * deliberately absent: an unreadable gate must never be reported as a known block. Kept here, next
         * to the code that produces the strings, so a new reason cannot silently become "unknown".
         */
        static final java.util.Set<String> BLOCKING = java.util.Set.of(
            "IDENTITY_MISMATCH", "TRUST_NOT_BOUND", "MAINTENANCE", "REGISTRATION_REQUIRED", "OLD_EXECUTION");

        /** A diagnostic only; never an admission decision. */
        public boolean knownBlock() {
            return !allowed && reason != null && BLOCKING.contains(reason);
        }
    }
    record Intent(String intentId, String executionId, Kind kind, String registrationDigest,
                  long epoch, String incarnation, String commandHash) {}
    record StopFact(StopBasis basis, String evidenceDigest, byte[] evidence,
                    Instant observedAt, Integer rootExitCode) {
        public StopFact { evidence = evidence == null ? null : evidence.clone(); }
        @Override public byte[] evidence() { return evidence == null ? null : evidence.clone(); }
    }
    record Execution(String executionId, Phase phase, Intent intent, StopFact stop) {}
    interface ClaimGuard {
        boolean lockAndCheckClaim(Connection connection);
        void reserveClaim(Connection connection, String businessRunId);
        static ClaimGuard none() {
            return new ClaimGuard() {
                public boolean lockAndCheckClaim(Connection connection) { return true; }
                public void reserveClaim(Connection connection, String businessRunId) {}
            };
        }
    }
    Admission admission(LocalBinding local);
    Intent prepareLaunch(LocalBinding local, String executionId, Kind kind, String commandHash);
    boolean recordNeverSubmitted(LocalBinding local, String executionId);
    void recordRunning(Intent expected);
    void recordStopped(Intent expected, StopFact fact);
    Optional<Execution> find(String executionId);
    List<Execution> unresolved();
}
