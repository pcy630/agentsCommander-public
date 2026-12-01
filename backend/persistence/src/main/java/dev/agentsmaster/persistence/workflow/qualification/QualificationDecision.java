package dev.agentsmaster.persistence.workflow.qualification;

import java.util.List;

/** Capability evidence only: never current A03, writer context, a reservation or a send permit. */
public record QualificationDecision(Status status, List<String> reasons, List<String> evidenceRefs) {
    public enum Status { VERIFIED, UNVERIFIED, FAILED }
    public QualificationDecision { reasons=List.copyOf(reasons); evidenceRefs=List.copyOf(evidenceRefs); }
    public boolean qualified() { return status==Status.VERIFIED; }
    public static QualificationDecision missing(String reason) {
        return new QualificationDecision(Status.UNVERIFIED,List.of(reason),List.of());
    }
}
