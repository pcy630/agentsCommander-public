/**
 * The contract generator's input framing and drift identity.
 *
 * <p>Checks that the new workflow event schema participates in the digest in a fixed order, CRLF is
 * normalized, and the generated file's header names the same inputs. The companion `--check` run is the
 * executable proof that an event-only change fails; this test pins the pure digest rules it relies on.
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {
    SCHEMA_INPUTS,
    buildGeneratedContract,
    digestDocuments,
    generateContract,
    inputSummaries,
    parseOpenApiDocument,
    readSchemaDocuments,
} from '../tools/contracts/generate-contracts.mjs';

const output = new URL('../src/api/generated/contracts.ts', import.meta.url);

test('schema inputs are the old contracts plus the workflow-v1 event schema in fixed order', () => {
    assert.deepEqual(SCHEMA_INPUTS.map(input => input.name), [
        'contracts/openapi.yaml',
        'contracts/events/v1.schema.json',
        'contracts/events/workflow-v1.schema.json',
    ]);
});

test('the digest is deterministic, CRLF-normalized and order-sensitive', () => {
    const documents = [
        {name: 'a.json', text: '{"a":1}\n'},
        {name: 'b.json', text: '{"b":2}\n'},
    ];
    assert.equal(digestDocuments(documents), digestDocuments(structuredClone(documents)));
    assert.equal(digestDocuments(documents), digestDocuments([
        {name: 'a.json', text: '{"a":1}\r\n'},
        {name: 'b.json', text: '{"b":2}\r\n'},
    ]));
    assert.notEqual(digestDocuments(documents), digestDocuments([...documents].reverse()));
    assert.notEqual(digestDocuments(documents), digestDocuments([
        documents[0],
        {name: 'b.json', text: '{"b":3}\n'},
    ]));
    assert.throws(() => digestDocuments([{name: '', text: 'x'}]), TypeError);
});

test('the generated header matches every declared input', async () => {
    const documents = await readSchemaDocuments();
    const combined = digestDocuments(documents);
    const summaries = inputSummaries(documents);
    const generated = await readFile(output, 'utf8');
    const header = generated.match(/^\/\/ Contract SHA-256: ([0-9a-f]{64})$/m);
    assert.ok(header, 'generated header carries a combined digest');
    assert.equal(header[1], combined);
    for (const summary of summaries) {
        assert.match(generated, new RegExp(`${summary.name.replace(/[.*+?^${}()|[\\]\\\\]/g, '\\\\$&')}=${summary.sha256}`));
    }
    assert.match(generated, /contracts\/events\/workflow-v1\.schema\.json=/);
});

test('modifying only the workflow event schema changes the digest', async () => {
    const documents = await readSchemaDocuments();
    const original = digestDocuments(documents);
    const mutated = documents.map(item => item.name === 'contracts/events/workflow-v1.schema.json'
        ? {...item, text: `${item.text}\n`} : item);
    assert.notEqual(digestDocuments(mutated), original);
});

test('generation consumes the supplied in-memory OpenAPI object, not a second path read', async () => {
    const synthetic = JSON.stringify({
        openapi: '3.0.0',
        info: {title: 'synthetic', version: '1'},
        paths: {},
        components: {schemas: {SyntheticOnly: {type: 'object',
            properties: {syntheticField: {type: 'string'}}},
        }},
    });
    const generated = await buildGeneratedContract([
        {name: 'contracts/openapi.yaml', text: synthetic},
        {name: 'contracts/events/v1.schema.json', text: '{}\n'},
        {name: 'contracts/events/workflow-v1.schema.json', text: '{}\n'},
    ]);
    assert.match(generated, /SyntheticOnly/);
    assert.match(generated, /syntheticField/);

    let reads = 0;
    const documents = await readSchemaDocuments();
    const production = await generateContract({readDocuments: async () => {
        reads += 1;
        return documents;
    }});
    assert.equal(reads, 1, 'the whole snapshot must come from one reader call');
    assert.equal(production, await readFile(output, 'utf8'));
});

test('OpenAPI parsing fails closed instead of deferring to a second read', () => {
    assert.deepEqual(parseOpenApiDocument('{"openapi":"3.0.0"}'), {openapi: '3.0.0'});
    assert.throws(() => parseOpenApiDocument('openapi: 3.0.0'), /must be a JSON object/);
    assert.throws(() => parseOpenApiDocument('[]'), /must be a JSON object/);
    assert.throws(() => parseOpenApiDocument(null), TypeError);
});
