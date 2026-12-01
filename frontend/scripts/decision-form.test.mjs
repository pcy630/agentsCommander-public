import test from 'node:test';
import assert from 'node:assert/strict';
import {
    answerLocked,
    buildDecisionAnswer,
    chooseOption,
    chooseSingleOption,
    createAnswerSender,
    decisionStateLabel,
    emptyDecisionFields,
    enterText,
    formQuestions,
    questionDraft,
    singleOptions,
} from '../src/app/decision-form.mjs';

const permission = () => ({
    decisionId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    runId: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
    kind: 'permission',
    question: '允许执行这条命令吗？',
    options: [
        {id: 'allow_once', label: '允许一次'},
        {id: 'reject', label: '拒绝'},
    ],
    questions: [],
    deliveryState: 'QUEUED',
});

/** One Codex-shaped form: a choice with options plus a free-text question. */
const mixedForm = () => ({
    decisionId: 'cccccccc-cccc-4ccc-8ccc-cccccccccccc',
    runId: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
    kind: 'question',
    question: 'The agent is waiting for an answer.',
    options: [],
    questions: [
        {
            id: 'scope', header: '范围', question: '改哪一部分？',
            options: [{id: '0', label: 'backend', description: '仅后端'},
                {id: '1', label: 'frontend', description: '仅前端'}],
        },
        {id: 'notes', header: '补充', question: '还有什么要说明的？', options: [], allowText: true},
    ],
    deliveryState: 'QUEUED',
});

const completeFormDraft = () => {
    let fields = emptyDecisionFields();
    fields = chooseOption(fields, 'scope', '1');
    return enterText(fields, 'notes', '保留原有登录方式\n并保留  两个空格 ');
};

test('permissionUsesObjectAnswer', async () => {
    const decision = permission();
    assert.equal(buildDecisionAnswer(decision, emptyDecisionFields()), null);
    assert.deepEqual(buildDecisionAnswer(decision, chooseSingleOption(emptyDecisionFields(), 'allow_once')),
        {optionId: 'allow_once'});

    // An option the native request never offered is not an answer the console may invent.
    assert.equal(buildDecisionAnswer(decision, {answers: {}, optionId: 'invented'}), null);
    // Nor is a value the request did offer stored as anything but the object shape.
    for (const answer of [buildDecisionAnswer(decision, chooseSingleOption(emptyDecisionFields(), 'reject'))]) {
        assert.equal(typeof answer, 'object');
        assert.equal(typeof answer.optionId, 'string');
        assert.deepEqual(Object.keys(answer), ['optionId']);
    }

    const posts = [];
    const submit = createAnswerSender(async (decisionId, answer) => { posts.push({decisionId, answer}); });
    assert.equal((await submit(decision, emptyDecisionFields())).status, 'INCOMPLETE');
    assert.equal((await submit(decision, chooseSingleOption(emptyDecisionFields(), 'reject'))).status, 'ACCEPTED');
    assert.equal(posts.length, 1);
    assert.deepEqual(posts[0], {decisionId: decision.decisionId, answer: {optionId: 'reject'}});
});

test('mixedFormSubmitsOnceOnlyWhenComplete', async () => {
    const decision = mixedForm();
    const questions = formQuestions(decision);
    assert.deepEqual(questions.map(question => question.id), ['scope', 'notes']);
    assert.deepEqual(questions.map(question => question.index), [0, 1]);
    assert.equal(questions[1].allowText, true);

    let fields = emptyDecisionFields();
    assert.equal(buildDecisionAnswer(decision, fields), null);
    fields = chooseOption(fields, 'scope', '1');
    // Still one unanswered question: the button stays disabled and nothing is sent.
    assert.equal(buildDecisionAnswer(decision, fields), null);

    fields = enterText(fields, 'notes', '保留原有登录方式\n并保留  两个空格 ');
    const answer = buildDecisionAnswer(decision, fields);
    assert.deepEqual(answer, {
        answers: {scope: {optionId: '1'}, notes: {text: '保留原有登录方式\n并保留  两个空格 '}},
    });
    // One request for the whole form, in question order, never one request per question.
    assert.deepEqual(Object.keys(answer.answers), ['scope', 'notes']);

    const posts = [];
    let release;
    const accepted = new Promise(resolve => { release = resolve; });
    const submit = createAnswerSender(async (decisionId, body) => {
        posts.push({decisionId, body});
        await accepted;
    });

    const firstClick = submit(decision, fields);
    // A second click while the first POST is in flight is the same intent, not a second delivery. Both are
    // started before the gate opens so the ordering is fixed, and neither can deadlock the other.
    const secondClick = submit(decision, fields);
    release();
    assert.deepEqual(await secondClick, {status: 'BUSY'});
    assert.equal(posts.length, 1, 'a double click is still one POST');
    assert.deepEqual(await firstClick, {status: 'ACCEPTED', replayed: false});
    // And a click after the accepted POST does not write the native stream again either.
    assert.deepEqual(await submit(decision, fields), {status: 'ACCEPTED', replayed: true});
    assert.equal(posts.length, 1);
    assert.deepEqual(posts[0], {decisionId: decision.decisionId, body: answer});
});

test('invalidAnswerRetainsDraft', async () => {    const decision = mixedForm();
    const fields = completeFormDraft();
    const before = JSON.stringify(fields);
    const expected = buildDecisionAnswer(decision, fields);
    assert.notEqual(expected, null);

    const posts = [];
    let refuse = true;
    const submit = createAnswerSender(async (decisionId, body) => {
        posts.push(body);
        if (refuse) throw Object.assign(new Error('Invalid request'), {code: 'INVALID_REQUEST'});
    });

    const refused = await submit(decision, fields);
    assert.equal(refused.status, 'FAILED');
    assert.equal(refused.cause.code, 'INVALID_REQUEST');
    // The draft is untouched, so the same form can be sent again after the user is told it failed.
    assert.equal(JSON.stringify(fields), before);
    assert.deepEqual(buildDecisionAnswer(decision, fields), expected);
    assert.deepEqual(questionDraft(fields, 'notes'), {text: '保留原有登录方式\n并保留  两个空格 '});

    refuse = false;
    assert.equal((await submit(decision, fields)).status, 'ACCEPTED');
    assert.equal(posts.length, 2);
    assert.deepEqual(posts[1], expected);
});

test('unsupported, expired and delivered are three different sentences', () => {
    // 裁定 D6：不支持必须读成「不支持」，不是「已失效」；EXPIRED/DELIVERED 各自保留语义。
    // 卡片与「已回应的提问」列表共用这张表，所以一处修正不会留下两种说法。
    const unsupported = decisionStateLabel('UNSUPPORTED');
    assert.match(unsupported, /不支持/);
    assert.match(unsupported, /无法/, 'and it says this question cannot be answered, as the card already did');
    assert.notEqual(unsupported, '已失效', 'an unsupported question never expired');

    assert.equal(decisionStateLabel('EXPIRED'), '已失效');
    assert.equal(decisionStateLabel('DELIVERED'), '已送达');
    assert.equal(decisionStateLabel('QUEUED'), '等待回应');
    assert.equal(decisionStateLabel('QUEUED', true), '正在提交…');
    assert.equal(decisionStateLabel('SENDING'), '已提交 · 等待送达');
    assert.equal(decisionStateLabel('SENDING', true), '已提交 · 等待送达', 'a sent card keeps the stored state');
});

test('expiredDecisionCannotSubmit', async () => {
    const fields = completeFormDraft();
    const posts = [];
    const submit = createAnswerSender(async (decisionId, body) => { posts.push({decisionId, body}); });

    for (const deliveryState of ['EXPIRED', 'DELIVERED', 'UNSUPPORTED', 'SENDING']) {
        const decision = {...mixedForm(), deliveryState};
        assert.equal(buildDecisionAnswer(decision, fields), null, deliveryState);
        assert.equal((await submit(decision, fields)).status, 'CLOSED', deliveryState);
    }
    assert.equal(posts.length, 0);

    // A decision with no id cannot be addressed at all.
    assert.equal((await submit({...mixedForm(), decisionId: ''}, fields)).status, 'INVALID');
});

test('everyQuestionIsAnsweredExactlyOnceAndOnlyWithWhatItOffered', () => {
    const decision = mixedForm();
    const withScope = chooseOption(emptyDecisionFields(), 'scope', '1');

    // Missing one question, an unknown question, an option of another question and a bare string all fail.
    assert.equal(buildDecisionAnswer(decision, {answers: {}, optionId: '1'}), null);
    assert.equal(buildDecisionAnswer(decision, {answers: {scope: {optionId: '1'}}}), null);
    assert.equal(buildDecisionAnswer(decision, {answers: {notes: {text: '好的'}}}), null);
    assert.equal(buildDecisionAnswer(decision, {answers: {scope: {optionId: 'backend'}, notes: {text: '好的'}}}), null);
    assert.equal(buildDecisionAnswer(decision, {answers: {scope: {optionId: '1'}, notes: {text: '  '}}}), null);
    assert.equal(buildDecisionAnswer(decision, {answers: {scope: {optionId: '1'}, notes: {}}}), null);
    // One question cannot carry both shapes at once.
    assert.equal(buildDecisionAnswer(decision, {answers: {scope: {optionId: '1', text: '1'}, notes: {text: '好'}}}), null);
    // Text is not accepted where the native request offered options and did not allow it.
    assert.equal(buildDecisionAnswer(decision, {answers: {scope: {text: '1'}, notes: {text: '好'}}}), null);
    // Nothing here is ever a string.
    const body = buildDecisionAnswer(decision, completeFormDraft());
    assert.notEqual(body, null);
    assert.equal(typeof body, 'object');
    assert.equal(Array.isArray(body), false);
    for (const value of Object.values(body.answers)) assert.equal(typeof value, 'object');
});

test('aBlankTextIsNotAnAnswerButInnerWhitespaceSurvives', () => {
    const decision = mixedForm();
    const questions = formQuestions(decision);
    const notes = questions[1];

    assert.equal(notes.allowText, true);
    const typed = '  第一行\n\n    缩进的一行  ';
    const fields = {...chooseOption(emptyDecisionFields(), 'scope', '0'), answers: {
        scope: {optionId: '0'}, notes: {text: typed},
    }};
    assert.deepEqual(buildDecisionAnswer(decision, fields), {answers: {
        scope: {optionId: '0'}, notes: {text: typed},
    }});
    assert.equal(typed, '  第一行\n\n    缩进的一行  ', 'the draft keeps what the user typed');
});

test('aFormThatCannotBeRenderedIsNotAnswerable', () => {
    const fields = completeFormDraft();
    const duplicate = {...mixedForm(), questions: [
        {id: 'scope', question: '哪个？', options: [{id: '0', label: 'backend'}]},
        {id: 'scope', question: '再问一次？', options: [{id: '0', label: 'backend'}]},
    ]};
    assert.equal(formQuestions(duplicate), null);
    assert.equal(buildDecisionAnswer(duplicate, fields), null);

    const noText = {...mixedForm(), questions: [{id: 'scope', question: '', options: []}]};
    assert.equal(formQuestions(noText), null);

    const noId = {...mixedForm(), questions: [{id: '', question: '哪个？', options: []}]};
    assert.equal(formQuestions(noId), null);
});

/** A form whose first question id is the one key every plain object already carries. */
const prototypeForm = () => ({
    decisionId: 'ffffffff-ffff-4fff-8fff-ffffffffffff',
    runId: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
    kind: 'question',
    question: 'The agent is waiting for an answer.',
    options: [],
    questions: [
        {id: '__proto__', header: '原型', question: '这是一道合法题目吗？',
            options: [{id: 'yes', label: '是'}, {id: 'no', label: '否'}]},
        {id: 'notes', header: '补充', question: '还有什么要说明的？', options: [], allowText: true},
    ],
    deliveryState: 'QUEUED',
});

test('prototypeNamedQuestionIsAnOwnSerializedAnswer', () => {
    const decision = prototypeForm();
    // A question id is an opaque string the native request chose; the card does not get to rename it.
    let fields = emptyDecisionFields();
    fields = chooseOption(fields, '__proto__', 'yes');
    fields = enterText(fields, 'notes', '可以');
    assert.deepEqual(questionDraft(fields, '__proto__'), {optionId: 'yes'});
    assert.deepEqual(Object.keys(fields.answers), ['__proto__', 'notes']);

    const answer = buildDecisionAnswer(decision, fields);
    assert.notEqual(answer, null);
    // Own keys, in question order, and the key set equals the question id set exactly.
    assert.equal(Object.hasOwn(answer.answers, '__proto__'), true);
    assert.deepEqual(Object.keys(answer.answers), ['__proto__', 'notes']);

    // What is posted is JSON, so the key has to survive serialisation as its own name — otherwise the
    // server receives a form with one question missing and refuses it as incomplete.
    const posted = JSON.parse(JSON.stringify(answer));
    assert.equal(Object.hasOwn(posted.answers, '__proto__'), true);
    assert.deepEqual(posted.answers['__proto__'], {optionId: 'yes'});
    assert.deepEqual(Object.keys(posted.answers), ['__proto__', 'notes']);

    // Building the answer must not write anything onto Object.prototype on the way.
    assert.equal(Object.hasOwn(Object.prototype, 'optionId'), false);
    assert.equal(Object.hasOwn(Object.prototype, 'text'), false);
    assert.equal(({}).optionId, undefined);
    assert.equal(({}).text, undefined);

    // A missing prototype-named question is still a refusal, not a silent pass.
    assert.equal(buildDecisionAnswer(decision, {answers: {notes: {text: '可以'}}}), null);
});

test('questionWithoutOptionsOffersTextAndChoiceKeepsItsOwnOptionId', () => {
    const decision = {decisionId: 'd', runId: 'r', kind: 'question', question: '名字？', deliveryState: 'QUEUED',
        options: [{id: 'stale', label: '不应出现'}],
        questions: [{id: 'name', question: '项目叫什么？', options: []}]};
    const questions = formQuestions(decision);
    assert.equal(questions[0].allowText, true, 'a question with nothing to choose is a text question');
    assert.deepEqual(questions[0].options, []);
    // The form is the answer; the row's own option list belongs to a permission, not to this form.
    assert.equal(singleOptions(decision).length, 1);
    assert.deepEqual(buildDecisionAnswer(decision, {answers: {name: {text: 'demo'}}}),
        {answers: {name: {text: 'demo'}}});
    assert.equal(buildDecisionAnswer(decision, {answers: {name: {optionId: 'stale'}}}), null);
});

test('anUnconfirmedAnswerStaysLockedAndIsNeverResent', async () => {
    // 结果待确认：卡片锁定、sender 拒发，直到一次成功快照确认仍可回答。
    const fields = completeFormDraft();
    const decision = mixedForm();
    const posts = [];
    let unconfirmed = true;
    const submit = createAnswerSender(async (decisionId, body) => { posts.push(body); },
        {blocked: () => unconfirmed});
    assert.equal(answerLocked({unconfirmed: true}), true, '待确认时提交按钮必须锁定');
    assert.equal(answerLocked({unconfirmed: false}), false, '没有待确认时保持可提交');

    const refused = await submit(decision, fields);
    assert.equal(refused.status, 'BUSY', '待确认期间不发第二次 POST');
    assert.equal(posts.length, 0);

    unconfirmed = false;
    assert.equal((await submit(decision, fields)).status, 'ACCEPTED', '核对确认仍可回答后可以有意重答');
    assert.equal(posts.length, 1);
});
