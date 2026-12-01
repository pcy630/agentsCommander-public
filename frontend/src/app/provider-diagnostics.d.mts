import type {Provider, ProviderCatalog} from '../api/core';

/** One declared capability, normalised to the three states the console may show. */
export interface CapabilityRow {
    key: string;
    /** The Chinese name for the ten contract keys; the raw key for anything newer. */
    label: string;
    support: 'SUPPORTED' | 'UNSUPPORTED' | 'UNVERIFIED';
    detail: string | null;
}

export declare const CAPABILITY_KEYS: ReadonlyArray<readonly [string, string]>;

/** `null` when the provider declares no capability map at all; a key it did not name is UNVERIFIED. */
export declare function capabilityRows(
    capabilities: Provider['capabilities'] | null | undefined,
): CapabilityRow[] | null;

export declare function capabilitySummary(rows: CapabilityRow[] | null | undefined): {
    supported: number; unsupported: number; unverified: number;
};

export declare function supportLabel(support: CapabilityRow['support']): string;

/** True only for the six codes the contract fixes; the page uses it to add the server's own sentence. */
export declare function isKnownProbeError(errorCode: string | null | undefined): boolean;

/** A specific sentence for a contract error code; generic failure for anything unknown; null for none. */
export declare function probeErrorText(errorCode: string | null | undefined): string | null;

/** The diagnostic facts the probe established, as label/value rows (null fields omitted). */
export declare function diagnosticsRows(diagnostics: ProviderCatalog['diagnostics'],
                                         cliVersion?: string | null): {
    label: string; value: string;
}[];
