/**
 * Keyboard and selection rules of the one popup menu the console uses.
 *
 * <p>Kept out of the component so the interesting part is a pure function: which item becomes active after
 * a key, whether the ends wrap, and what a disabled entry does. The component owns only rendering and the
 * document-level listeners; every decision about "where does the cursor go" is made here.
 */

/** @typedef {{id: string, disabled?: boolean}} MenuEntry */

/**
 * Indexes of the entries a cursor may land on, in display order.
 * @param {MenuEntry[]} items
 * @returns {number[]}
 */
export function enabledIndexes(items) {
    const list = Array.isArray(items) ? items : [];
    const indexes = [];
    for (let index = 0; index < list.length; index += 1) {
        if (!list[index]?.disabled) indexes.push(index);
    }
    return indexes;
}

/**
 * The next enabled index `delta` entries away, wrapping at both ends.
 *
 * @param {MenuEntry[]} items
 * @param {number} current the active index, or -1 when nothing is active
 * @param {number} delta +1 down, -1 up
 * @returns {number} the new index, or -1 when there is nothing selectable
 */
export function stepIndex(items, current, delta) {
    const enabled = enabledIndexes(items);
    if (enabled.length === 0) return -1;
    if (!enabled.includes(current)) {
        // Nothing was active: enter the list from the end the movement came from.
        return delta > 0 ? enabled[0] : enabled[enabled.length - 1];
    }
    const position = enabled.indexOf(current);
    const next = (position + delta + enabled.length) % enabled.length;
    return enabled[next];
}

/**
 * The first or last enabled index.
 * @param {MenuEntry[]} items
 * @param {'first'|'last'} edge
 * @returns {number}
 */
export function edgeIndex(items, edge) {
    const enabled = enabledIndexes(items);
    if (enabled.length === 0) return -1;
    return edge === 'last' ? enabled[enabled.length - 1] : enabled[0];
}

/**
 * The first enabled entry whose label starts with the typed prefix, starting after the active one.
 *
 * <p>Type-ahead wraps like the arrow keys, and an empty prefix keeps whatever is active: a stray keystroke
 * must not silently move the selection away from what the user already chose.
 *
 * @param {MenuEntry[]} items
 * @param {{id: string, label: string, disabled?: boolean}[]} labelled entries with their visible text
 * @param {string} prefix
 * @param {number} current
 * @returns {number} the matched index, or -1 when nothing matches
 */
export function typeaheadIndex(items, labelled, prefix, current) {
    const needle = (prefix ?? '').trim().toLocaleLowerCase();
    if (!needle) return -1;
    const list = Array.isArray(labelled) ? labelled : [];
    const start = list.length === 0 ? 0 : Math.max(0, current) % list.length;
    for (let offset = 1; offset <= list.length; offset += 1) {
        const index = (start + offset) % list.length;
        const entry = list[index];
        if (!entry || entry.disabled) continue;
        if (String(entry.label ?? '').toLocaleLowerCase().startsWith(needle)) return index;
    }
    return -1;
}

/**
 * The index the cursor starts on when the menu opens: the selected entry, else the first selectable one.
 * @param {MenuEntry[]} items
 * @param {string} selectedId
 * @returns {number}
 */
export function initialIndex(items, selectedId) {
    const list = Array.isArray(items) ? items : [];
    const selected = list.findIndex(item => item?.id === selectedId && !item?.disabled);
    return selected >= 0 ? selected : edgeIndex(list, 'first');
}
