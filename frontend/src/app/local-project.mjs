/**
 * The local-directory form's rules, kept out of React (design §5.6).
 *
 * <p>The server decides where a folder lives: the form only names one folder under the configured
 * projects root. So the form's whole job is to refuse what cannot be a folder name, ask the server what
 * that name currently is, and send one of three requests — create, adopt, or open.
 *
 * <p>The rules here mirror the server's, not the other way round: the server re-validates and re-inspects
 * every submit, and a name that passed here can still be refused there. This module only keeps the page
 * from asking a question whose answer is already known.
 */

/** The server's documented maximum for one path segment. */
export const FOLDER_NAME_MAX = 255;

/** How long the form waits after a keystroke before asking the server (design: debounce). */
export const INSPECT_DEBOUNCE_MS = 350;

/** The three answers `POST /api/projects/local/inspect` can give. */
const STATES = ['MISSING', 'EXISTS_UNREGISTERED', 'REGISTERED'];

/** Characters a folder name may not contain even though they are invisible in the field. */
const CONTROL = /[\u0000-\u001f\u007f]/;

/** An absolute POSIX path, an absolute Windows path, or a drive-relative one (`C:foo`). */
const ABSOLUTE = /^(?:[\\/]|[A-Za-z]:)/;

function text(value) {
    return typeof value === 'string' ? value.trim() : '';
}

/**
 * Whether the field holds one folder name the server could accept.
 *
 * <p>`value` is trimmed first, so pasting a name with a stray space at either end is not an error — the
 * trimmed name is what travels. Spaces *inside* the name are ordinary characters, and Chinese is treated
 * exactly like Latin text: the server joins the segment to its root, it does not transliterate.
 *
 * @param {unknown} value what the user typed
 * @returns {{ok: true, value: string} | {ok: false, reason: 'EMPTY' | 'SEPARATOR' | 'DOTS'
 *     | 'ABSOLUTE' | 'TOO_LONG' | 'WHITESPACE'}}
 */
export function validateFolderName(value) {
    if (typeof value !== 'string') return {ok: false, reason: 'EMPTY'};
    const trimmed = value.trim();
    if (!trimmed) return {ok: false, reason: 'EMPTY'};
    // NUL, newline, tab and friends: the user cannot see them, and a path built from them is not the
    // name on screen. Refused here so the server never has to explain a name the user did not type.
    if (CONTROL.test(trimmed)) return {ok: false, reason: 'WHITESPACE'};
    // Checked before the separator rule so `/srv/x` and `C:\x` are reported as "that is a path", which is
    // the mistake the form has to undo, not "remove the slashes".
    if (ABSOLUTE.test(trimmed)) return {ok: false, reason: 'ABSOLUTE'};
    if (trimmed.includes('/') || trimmed.includes('\\')) return {ok: false, reason: 'SEPARATOR'};
    if (trimmed === '.' || trimmed === '..') return {ok: false, reason: 'DOTS'};
    if (trimmed.length > FOLDER_NAME_MAX) return {ok: false, reason: 'TOO_LONG'};
    return {ok: true, value: trimmed};
}

const LABELS = {
    MISSING: '创建项目',
    EXISTS_UNREGISTERED: '确认创建',
    REGISTERED: '打开已有项目',
};

const NOTES = {
    MISSING: null,
    EXISTS_UNREGISTERED: '文件夹已存在，建议修改文件夹名；继续将使用该文件夹创建项目。',
    REGISTERED: '该目录已有项目，将直接打开，不会修改目录内容。',
};

/**
 * What the form shows for one inspection answer.
 *
 * <p>`REGISTERED` is the one state where the provider and project name are hidden: the server ignores
 * both, because the project already exists. A `null` state (empty field, invalid name, request in flight)
 * keeps the fields visible with the create label, so the form does not jump while the user types.
 *
 * @param {string | null | undefined} state the server's `state`, or null when there is no answer yet
 * @param {string} folderName the name the answer belongs to
 * @param {Array<object> | null | undefined} providers the registry, only used to say whether choosing is
 *     possible at all
 */
export function inspectionView(state, folderName, providers) {
    const known = STATES.includes(state) ? state : null;
    return {
        state: known,
        folderName: typeof folderName === 'string' ? folderName : '',
        buttonLabel: known ? LABELS[known] : LABELS.MISSING,
        providerRequired: known !== 'REGISTERED',
        fieldsVisible: known !== 'REGISTERED',
        note: known ? NOTES[known] : null,
        providersAvailable: Array.isArray(providers) && providers.length > 0,
    };
}

/**
 * The inspection answer that may still describe the field, or null when it is stale.
 *
 * <p>Two guards, because either alone leaves a gap. `requestedName` vs `currentName` answers "the user
 * edited the field while the request was in flight"; `result.folderName` answers "the server answered
 * about a different name than the one asked". Only an answer that agrees with both is the field's.
 */
export function acceptInspection(requestedName, currentName, result) {
    const asked = text(requestedName);
    if (!asked || asked !== text(currentName)) return null;
    if (!result || typeof result !== 'object') return null;
    if (!STATES.includes(result.state)) return null;
    if (text(result.folderName) !== asked) return null;
    return result;
}

/**
 * The body of `POST /api/projects/local` for one state.
 *
 * <p>Only fields the server reads are sent. A registered folder gets the name alone — a provider or a new
 * project name would be ignored, and sending one would suggest it changed something. `acceptExisting`
 * belongs to `EXISTS_UNREGISTERED` only; `MISSING` has nothing to confirm because the server creates it.
 *
 * @param {string | null | undefined} state the state the user is looking at
 * @param {unknown} folderName the field's value
 * @param {{name?: string | null, providerId?: string | null} | null} [selection]
 * @returns {{folderName: string, name?: string, providerId?: string, acceptExisting?: true} | null}
 *     null when the request would be refused before it is sent (invalid name, unknown state, and no
 *     provider for a project that has to be created)
 */
export function createBody(state, folderName, selection) {
    const check = validateFolderName(folderName);
    if (!check.ok) return null;
    if (state === 'REGISTERED') return {folderName: check.value};
    if (state !== 'MISSING' && state !== 'EXISTS_UNREGISTERED') return null;
    const providerId = text(selection?.providerId);
    if (!providerId) return null;
    const body = {folderName: check.value, providerId};
    const name = text(selection?.name);
    if (name) body.name = name;
    if (state === 'EXISTS_UNREGISTERED') body.acceptExisting = true;
    return body;
}
