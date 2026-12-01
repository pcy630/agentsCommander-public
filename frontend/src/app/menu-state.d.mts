/** One selectable entry of the console's popup menu. */
export type MenuItem = {
    id: string;
    label: string;
    /** A second line under the label: what choosing this entry means. */
    description?: string | null;
    /** A short right-aligned mark, for example the provider id next to its display name. */
    hint?: string | null;
    disabled?: boolean;
    /** Entries with the same group are rendered under one heading, in first-seen order. */
    group?: string | null;
};

/** The cursor rule used when the menu opens. */
export declare function initialIndex(items: readonly {id: string; disabled?: boolean}[], selectedId: string): number;

/** The next enabled index, wrapping at both ends. */
export declare function stepIndex(items: readonly {id: string; disabled?: boolean}[], current: number, delta: number): number;

/** The first or last enabled index. */
export declare function edgeIndex(items: readonly {id: string; disabled?: boolean}[], edge: 'first' | 'last'): number;

/** The first enabled label starting with `prefix`, searching forward from `current`. */
export declare function typeaheadIndex(
    items: readonly {id: string; disabled?: boolean}[],
    labelled: readonly {id: string; label: string; disabled?: boolean}[],
    prefix: string,
    current: number,
): number;
