package dev.agentsmaster.persistence.container;

import java.util.List;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.LocalBinding;
import dev.agentsmaster.persistence.container.ContainerExecutionGate.Phase;

/** Restricted local installer/control port. No unsigned admission or hold release. */
public interface ContainerGateControl {
    record Installation(String installationId, String deploymentId, String storageId,
                        String restoreEpoch, String operationId) {}
    record Challenge(String installationId, String deploymentId, String storageId,
                     String restoreEpoch, long deploymentEpoch, String startupChallenge,
                     String appIncarnation, long revision, long generation,
                     String trustState, String keyId, String hostLedgerId) {}
    record Receipt(String proofId, String proofDigest, String operationId,
                   String certificateDigest, long generation) {}
    record GateSnapshot(String identitySource, Challenge binding, String registrationState,
                        String registrationDigest, String maintenanceOperation,
                        String maintenanceState, List<Receipt> receipts, Long nextReceiptAfter) {
        public GateSnapshot { receipts = List.copyOf(receipts); }
    }
    record FrozenIntent(String intentId, String executionId, Phase phase, String commandHash) {}
    record MaintenanceSnapshot(String operationId, String oldRegistrationDigest,
                               byte[] oldRegistration, long revision, String state,
                               String coverage, String intentSetHash, List<FrozenIntent> intents) {
        public MaintenanceSnapshot { oldRegistration = oldRegistration.clone(); intents = List.copyOf(intents); }
        @Override public byte[] oldRegistration() { return oldRegistration.clone(); }
    }
    record Acceptance(String result, String digest, Challenge challenge, Receipt receipt) {}
    void initialize(Installation installation);
    Challenge beginStartup(LocalBinding local);
    Challenge readChallenge(LocalBinding local);
    GateSnapshot status(long receiptAfter, int limit);
    Acceptance acceptEvidence(LocalBinding local, String evidenceDigest);
    MaintenanceSnapshot beginMaintenance(String operationId, String oldRegistrationDigest);
    MaintenanceSnapshot snapshotMaintenance(String operationId, String oldRegistrationDigest);
}
