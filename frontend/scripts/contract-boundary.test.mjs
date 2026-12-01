import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';
import {buildDecisionAnswer, chooseOption, chooseSingleOption, emptyDecisionFields, enterText} from '../src/app/decision-form.mjs';
const schema = JSON.parse(await readFile(new URL('../../contracts/events/v1.schema.json', import.meta.url), 'utf8'));
const ajv = new Ajv2020({ strict: true });
addFormats(ajv);
const valid = ajv.compile(schema);
const fixture = () => ({ eventId:'00000000-0000-0000-0000-000000000001', seq:'9007199254740993', runtimeId:null, runtimeEpoch:null, sessionId:null, taskId:null, type:'task.queued', occurredAt:'2026-10-10T12:00:00Z', schemaVersion:1, sourceType:'domain', payload:{} });
test('cursor exceeding JavaScript precision survives as a decimal string', () => { const event=fixture(); assert.equal(valid(event),true,JSON.stringify(valid.errors)); assert.equal(BigInt(JSON.parse(JSON.stringify(event)).seq),9007199254740993n); });
test('number, negative, leading zero and exponential cursors are rejected', () => { for(const seq of [9007199254740992,'-1','01','1e10','', '12345678901234567890']) assert.equal(valid({...fixture(),seq}),false); });
test('all nullable envelope bindings must be explicitly present', () => { for(const key of ['runtimeId','runtimeEpoch','sessionId','taskId']) { const event=fixture(); delete event[key]; assert.equal(valid(event),false); } });
test('unknown envelope fields and schema versions are rejected', () => { assert.equal(valid({...fixture(),secret:'bad'}),false); assert.equal(valid({...fixture(),$defs:{}}),false); assert.equal(valid({...fixture(),schemaVersion:2}),false); });
test('bindings require UUIDs, nonnegative epochs and valid timestamps', () => { assert.equal(valid({...fixture(),runtimeId:'fake'}),false); assert.equal(valid({...fixture(),runtimeEpoch:-1}),false); assert.equal(valid({...fixture(),occurredAt:'tomorrow'}),false); });
test('completed message lifecycle event types are valid envelopes', () => {
  for (const type of ['output.message.started','output.message.completed']) {
    const event = fixture();
    event.type = type;
    event.payload = { messageId:'message-1', stream:'stdout' };
    assert.equal(valid(event), true, JSON.stringify(valid.errors));
  }
});
// ---------------------------------------------------------------------------------------------------
// The decision answer boundary (design §5.1/§5.4): one complete answer per native request, in one of two
// object shapes and never a bare string. `DecisionAnswerRequest.answer` is open in the published schema on
// purpose — only the stored row knows which options were offered — so the console keeps its own strict
// shape here, and this file proves that what the page builds is that shape, not a string the server would
// have to interpret.
// ---------------------------------------------------------------------------------------------------
const answerFixture = {
  oneOf: [
    { type: 'object', additionalProperties: false, required: ['optionId'],
      properties: { optionId: { type: 'string', minLength: 1 } } },
    { type: 'object', additionalProperties: false, required: ['answers'],
      properties: { answers: {
        type: 'object', minProperties: 1, propertyNames: { minLength: 1 },
        additionalProperties: { oneOf: [
          { type: 'object', additionalProperties: false, required: ['optionId'],
            properties: { optionId: { type: 'string', minLength: 1 } } },
          { type: 'object', additionalProperties: false, required: ['text'],
            properties: { text: { type: 'string', pattern: '\\S' } } },
        ] },
      } } },
  ],
};
const strictAnswer = new Ajv2020({ strict: true }).compile(answerFixture);

const permissionDecision = () => ({
  decisionId: '11111111-1111-4111-8111-111111111111',
  runId: '22222222-2222-4222-8222-222222222222',
  kind: 'permission',
  question: '允许执行这条命令吗？',
  options: [{ id: 'allow_once', label: '允许一次' }, { id: 'reject', label: '拒绝' }],
  questions: [],
  deliveryState: 'QUEUED',
});

const formDecision = () => ({
  decisionId: '33333333-3333-4333-8333-333333333333',
  runId: '22222222-2222-4222-8222-222222222222',
  kind: 'question',
  question: 'The agent is waiting for an answer.',
  options: [],
  questions: [
    { id: 'scope', header: '范围', question: '改哪一部分？',
      options: [{ id: '0', label: 'backend' }, { id: '1', label: 'frontend' }] },
    { id: 'notes', header: '补充', question: '还有什么要说明的？', options: [], allowText: true },
  ],
  deliveryState: 'QUEUED',
});

const formDraft = () => enterText(chooseOption(emptyDecisionFields(), 'scope', '1'), 'notes', '保留原有登录方式\n 以及缩进');

test('strictAnswerContractRefusesABareString', () => {
  // Each rejected shape is one the server refuses as well: a string, a string per question, a partial form.
  assert.equal(strictAnswer('allow_once'), false);
  assert.equal(strictAnswer({ answers: { scope: '0' } }), false);
  assert.equal(strictAnswer({ answers: { scope: { optionId: '1' }, notes: { optionId: 'x', text: 'y' } } }), false);
  assert.equal(strictAnswer({ answers: { scope: { text: '   ' } } }), false);
  assert.equal(strictAnswer({ optionId: 'allow_once', answers: {} }), false);
  // The schema cannot know which questions exist; the console refuses a partial form before any POST, so
  // the key set equals the question ids instead of relying on the server to notice a missing one.
  assert.equal(buildDecisionAnswer(formDecision(), chooseOption(emptyDecisionFields(), 'scope', '1')), null);

  const permissionAnswer = buildDecisionAnswer(permissionDecision(), chooseSingleOption(emptyDecisionFields(), 'allow_once'));
  const formAnswer = buildDecisionAnswer(formDecision(), formDraft());
  for (const answer of [permissionAnswer, formAnswer]) {
    assert.equal(strictAnswer(answer), true, JSON.stringify(strictAnswer.errors));
  }
  assert.deepEqual(permissionAnswer, { optionId: 'allow_once' });
  assert.deepEqual(formAnswer, { answers: { scope: { optionId: '1' }, notes: { text: '保留原有登录方式\n 以及缩进' } } });
});

test('thePublishedAnswerKeepsTheTwoObjectShapesTheConsoleBuilds', async () => {
  // The file is YAML with JSON escapes inside description strings; unescaping keeps the assertions on the
  // documented wording instead of on the serialisation of the document.
  const contract = (await readFile(new URL('../../contracts/openapi.yaml', import.meta.url), 'utf8'))
    .replaceAll('\\"', '"');
  // The console's strict shape above is the documented shape, not a private invention.
  assert.match(contract, /takes \{"optionId":"<offered option id>"\}/);
  assert.match(contract, /a form takes \{"answers":\{"<questionId>":\{"optionId":"<offered option id>"\} or \{"text":"<free text>"\}\}\}/);
  assert.match(contract, /A bare string is refused\./);
  // A question is a form entry with its own id and text; a question without an id cannot be answered.
  assert.match(contract, /"DecisionQuestion":\s+\{[\s\S]*?"required": \[\s+"id",\s+"question"\s+\]/);
});
