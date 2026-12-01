import type {LocalDirectory, Provider} from '../api/core';

/** Why one folder name cannot be submitted; each maps to one sentence in the form. */
export type FolderNameReason = 'EMPTY' | 'SEPARATOR' | 'DOTS' | 'ABSOLUTE' | 'TOO_LONG' | 'WHITESPACE';

export type FolderNameCheck =
    | {ok: true; value: string}
    | {ok: false; reason: FolderNameReason};

export declare const FOLDER_NAME_MAX: 255;
export declare const INSPECT_DEBOUNCE_MS: 350;

/** One segment under the projects root; the value is trimmed. */
export declare function validateFolderName(value: unknown): FolderNameCheck;

export type LocalDirectoryState = LocalDirectory['state'];

/** What the form renders for one inspection answer (or none yet). */
export interface InspectionView {
    state: LocalDirectoryState | null;
    folderName: string;
    buttonLabel: string;
    providerRequired: boolean;
    fieldsVisible: boolean;
    note: string | null;
    providersAvailable: boolean;
}

export declare function inspectionView(
    state: LocalDirectoryState | null | undefined,
    folderName: string,
    providers?: Provider[] | null,
): InspectionView;

/** The answer when it still describes the field, else null. */
export declare function acceptInspection(
    requestedName: unknown,
    currentName: unknown,
    result: LocalDirectory | null | undefined,
): LocalDirectory | null;

export interface LocalProjectBody {
    folderName: string;
    name?: string;
    providerId?: string;
    acceptExisting?: true;
}

/** The create request for one state; null when it would be refused before it is sent. */
export declare function createBody(
    state: LocalDirectoryState | null | undefined,
    folderName: unknown,
    selection?: {name?: string | null; providerId?: string | null} | null,
): LocalProjectBody | null;
