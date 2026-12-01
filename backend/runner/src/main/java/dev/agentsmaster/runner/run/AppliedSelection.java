package dev.agentsmaster.runner.run;

import dev.agentsmaster.adapter_api.ApprovalMode;
import dev.agentsmaster.adapter_api.driver.DriverSession;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Compares what the run asked for with what the native receipt actually reported (design §4.2).
 *
 * <p>Only a field the receipt <b>observed</b> can contradict the request. A missing value is "not
 * reported", never "different": the CLI may simply not echo that field, and rejecting on absence would
 * refuse working turns. The receipt's {@code verified} flag is not consulted either — it summarises the
 * adapter's own bookkeeping, while this decision is per field.
 *
 * <p>Both sides are already standard values: each profile normalises its own native aliases before it
 * builds {@link DriverSession.Applied}, so this class never learns a vendor dialect. A request that left a
 * field to the CLI's own default ({@code null}) imposes no constraint on that field, whatever the receipt
 * reports.
 */
public final class AppliedSelection {

    private AppliedSelection() {}

    /**
     * The fields whose observed value contradicts the frozen request, in a stable order.
     *
     * @return an empty list when nothing observed conflicts; the caller must then allow the submit
     */
    public static List<String> mismatchedFields(RunSelection selection, DriverSession.Applied applied) {
        Objects.requireNonNull(selection, "selection");
        if (applied == null) return List.of();
        List<String> mismatched = new ArrayList<>(4);
        if (differs(selection.model(), applied.model())) mismatched.add("model");
        if (differs(selection.approvalPolicy(), applied.approvalPolicy())) mismatched.add("approvalPolicy");
        if (differs(selection.thoughtLevel(), applied.thoughtLevel())) mismatched.add("thoughtLevel");
        if (differs(normaliseSandbox(selection.sandbox()), normaliseSandbox(applied.sandbox())))
            mismatched.add("sandbox");
        return List.copyOf(mismatched);
    }

    private static boolean differs(String requested, String observed) {
        if (requested == null || observed == null) return false;
        return !requested.equals(observed);
    }

    /** The one shared comparison rule adapters also use: {@code read-only} and its native alias agree. */
    private static String normaliseSandbox(String sandbox) {
        return sandbox == null ? null : ApprovalMode.normalizeSandbox(sandbox);
    }
}
