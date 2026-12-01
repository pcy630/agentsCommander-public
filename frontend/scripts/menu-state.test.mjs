import test from 'node:test';
import assert from 'node:assert/strict';
import {edgeIndex, enabledIndexes, initialIndex, stepIndex, typeaheadIndex} from '../src/app/menu-state.mjs';

const items = (...flags) => flags.map((flag, index) => ({id: `i${index}`, label: `条目${index}`, disabled: flag === 'x'}));

test('the enabled list skips disabled entries and tolerates no list at all', () => {
    assert.deepEqual(enabledIndexes(items('', 'x', '')), [0, 2]);
    assert.deepEqual(enabledIndexes(undefined), []);
    assert.deepEqual(enabledIndexes([]), []);
});

test('arrows wrap at both ends and skip disabled entries', () => {
    const list = items('', 'x', '');
    assert.equal(stepIndex(list, 0, 1), 2, 'down from the first enabled entry skips the disabled one');
    assert.equal(stepIndex(list, 2, 1), 0, 'down from the last wraps to the first');
    assert.equal(stepIndex(list, 0, -1), 2, 'up from the first wraps to the last');
});

test('an empty cursor enters from the moving end', () => {
    const list = items('', '', '');
    assert.equal(stepIndex(list, -1, 1), 0);
    assert.equal(stepIndex(list, -1, -1), 2);
});

test('a list with nothing selectable has no cursor', () => {
    assert.equal(stepIndex(items('x', 'x'), -1, 1), -1);
    assert.equal(edgeIndex(items('x'), 'first'), -1);
    assert.equal(stepIndex([], 0, 1), -1);
});

test('Home and End land on the first and last enabled entries', () => {
    const list = items('x', '', '', 'x');
    assert.equal(edgeIndex(list, 'first'), 1);
    assert.equal(edgeIndex(list, 'last'), 2);
});

test('a disabled entry is never the initial cursor', () => {
    const list = [{id: 'a', label: 'a', disabled: true}, {id: 'b', label: 'b'}];
    assert.equal(initialIndex(list, 'a'), 1, 'the selected but disabled entry falls back to the first enabled one');
    assert.equal(initialIndex([{id: 'a', label: 'a'}, {id: 'b', label: 'b'}], 'b'), 1);
    assert.equal(initialIndex([], 'b'), -1);
});

test('type-ahead matches a label prefix and keeps the current entry when nothing matches', () => {
    const list = [
        {id: 'a', label: 'Always Ask'},
        {id: 'b', label: 'Bypass', disabled: true},
        {id: 'c', label: 'Codex'},
    ];
    assert.equal(typeaheadIndex(list, list, 'co', 0), 2);
    assert.equal(typeaheadIndex(list, list, 'by', 0), -1, 'a disabled match is not a destination');
    assert.equal(typeaheadIndex(list, list, 'zz', 0), -1);
    assert.equal(typeaheadIndex(list, list, '', 0), -1, 'an empty prefix never moves the cursor');
});

test('type-ahead searches forward from the active entry and wraps', () => {
    const list = [{id: 'a', label: 'Alpha'}, {id: 'b', label: 'Anvil'}, {id: 'c', label: 'Beta'}];
    assert.equal(typeaheadIndex(list, list, 'a', 1), 0, 'from Anvil the next Alpha is the wrapped first entry');
    assert.equal(typeaheadIndex(list, list, 'b', 0), 2);
});
