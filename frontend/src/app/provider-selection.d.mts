import type {Provider} from '../api/core';

/**
 * The provider a new form starts on: the project's valid default, else the only supported provider,
 * else null because the user must choose.
 */
export declare function initialProviderId(
    providers: Provider[] | null | undefined,
    projectDefault: string | null | undefined,
): string | null;

/**
 * Why a conversation cannot run any more, or null when its provider is still registered.
 *
 * An existing conversation whose provider left the registry keeps its stored rows but has no executor:
 * it must not send a new message and must not write model/effort defaults, and it must not inherit a
 * default permission from the absence of a provider.
 */
export declare function providerUnavailableReason(
    conversationProviderId: string | null | undefined,
    providers: Provider[] | null | undefined,
): string | null;
