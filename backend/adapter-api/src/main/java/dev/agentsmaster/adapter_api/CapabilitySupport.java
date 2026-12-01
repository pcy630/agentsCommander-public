package dev.agentsmaster.adapter_api;

/**
 * What one adapter says about one {@link Capability}, under a named baseline.
 *
 * <p>It is a statement by the adapter, not a result of the current account, the current model or the
 * current run: {@link Support#SUPPORTED} means "this dialect carries it and the adapter implements it",
 * never "it was proven in this deployment". A capability the adapter has not proven is
 * {@link Support#UNVERIFIED}, which a console must present as unknown rather than as absent or present.
 *
 * <p>{@code detail} is a short, de-identified explanation shown beside the value ("no native question
 * surface in the pinned ACP profile"). It is never a raw protocol frame or a credential-bearing path.
 */
public record CapabilitySupport(Support support, String detail) {

    public enum Support { SUPPORTED, UNSUPPORTED, UNVERIFIED }

    public CapabilitySupport {
        if (support == null) throw new IllegalArgumentException("support is required");
        if (detail != null && detail.isBlank()) detail = null;
    }

    public static CapabilitySupport of(Support support) { return new CapabilitySupport(support, null); }
}
