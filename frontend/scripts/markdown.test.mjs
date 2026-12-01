import test, {after} from 'node:test';
import assert from 'node:assert/strict';
import {fileURLToPath} from 'node:url';
import {createElement} from 'react';
import {renderToStaticMarkup} from 'react-dom/server';
import {createServer} from 'vite';

// Exercise the production TSX with the same Vite transforms as the app, without adding a second
// renderer or relying on source-string assertions. No browser or backend is needed for these tests.
const server = await createServer({root: fileURLToPath(new URL('..', import.meta.url)),
    server: {middlewareMode: true, watch: null}, appType: 'custom',
    optimizeDeps: {noDiscovery: true, include: []}});
after(() => server.close());
const {Markdown} = await server.ssrLoadModule('/src/app/Markdown.tsx');
const {MessageTimeline} = await server.ssrLoadModule('/src/app/MessageTimeline.tsx');
const {DecisionCard} = await server.ssrLoadModule('/src/app/DecisionCard.tsx');
const render = text => renderToStaticMarkup(createElement(Markdown, {text}));

test('CommonMark headings, emphasis, nested lists, quotes and code retain their structure', () => {
    const html = render('# Heading\n\nA **bold** and *italic* paragraph with `inline`.\n\n'
        + '> quoted\n\n1. first\n   - nested\n2. second\n\n```js\nconst x = "<tag>";\n```');
    for (const tag of ['h1', 'strong', 'em', 'blockquote', 'ol', 'ul', 'pre', 'code'])
        assert.match(html, new RegExp(`<${tag}[ >]`));
    assert.match(html, /<ol>[\s\S]*<ul>[\s\S]*nested/);
    assert.match(html, /const x = &quot;&lt;tag&gt;&quot;;/);
    // React's `tabIndex` is serialised as the HTML attribute `tabindex`; the property on the component is
    // what the page uses, so the expectation follows the rendered attribute instead of renaming it.
    assert.match(html, /<pre tabindex="0" aria-label="代码，可横向滚动">/);
});

test('GFM tables, strikethrough, autolinks and disabled task checkboxes render', () => {
    const html = render('~~old~~ https://example.com\n\n- [x] done\n- [ ] pending\n\n'
        + '| Name | Result |\n| --- | ---: |\n| build | passed |');
    assert.match(html, /<del>old<\/del>/);
    assert.match(html, /href="https:\/\/example.com"/);
    assert.match(html, /type="checkbox" disabled="" checked=""/);
    assert.equal((html.match(/type="checkbox"/g) ?? []).length, 2);
    assert.match(html, /class="markdown-table-scroll" role="region"/);
    assert.match(html, /<table><thead>[\s\S]*<tbody>[\s\S]*passed/);
});

test('raw HTML stays visible text and cannot execute', () => {
    const html = render('<script>alert(1)</script>\n\n<img src=x onerror=alert(2)>\n\n'
        + '<iframe src="https://example.com"></iframe>');
    assert.doesNotMatch(html, /<(script|img|iframe)\b/);
    assert.match(html, /&lt;script&gt;alert\(1\)&lt;\/script&gt;/);
    assert.match(html, /&lt;img src=x onerror=alert\(2\)&gt;/);
});

for (const destination of ['javascript:alert%281%29', 'JaVaScRiPt:alert%281%29',
    'jav&#x61;script:alert%281%29', 'data:text/html,attack', 'vbscript:msgbox%281%29', 'file:///secret']) {
    test(`unsafe link is plain label: ${destination}`, () => {
        const html = render(`[preserved label](${destination})`);
        assert.match(html, /preserved label/);
        assert.doesNotMatch(html, /<a\b|href=/);
    });
}

test('safe links retain titles and use safe external rel', () => {
    const html = render('[docs](https://example.com "Guide") [mail](mailto:a@example.com) [local](/docs)');
    assert.equal((html.match(/rel="noopener noreferrer"/g) ?? []).length, 3);
    assert.match(html, /title="Guide"/);
    assert.match(html, /href="mailto:a@example.com"/);
    assert.match(html, /href="\/docs"/);
});

test('unfinished streamed syntax never throws or loses the body', () => {
    for (const suffix of ['**unfinished', '[unfinished](https://example.com', '`unfinished',
        '```ts\nunfinished', '| unfinished | value |\n| ---', '<script>unfinished']) {
        const text = `Preserved introduction\n\n${suffix}`;
        for (let length = 22; length <= text.length; length++)
            assert.match(render(text.slice(0, length)), /Preserved introduction/);
        assert.match(render(text), /unfinished/);
    }
});

test('user, agent and streaming message bodies use identical Markdown markup', () => {
    const body = '# Shared\n\n| A | B |\n| - | - |\n| one | two |\n\n```js\nconst x = 1;\n```';
    const expected = renderToStaticMarkup(createElement(Markdown, {text: body, className: 'bubble-body'}));
    const props = {busy:false, drafts:{}, onField(){}, async onAnswer(){}};
    for (const role of ['user','agent']) {
        const html = renderToStaticMarkup(createElement(MessageTimeline, {...props, tail:null,
            snapshot:{runs:[], decisions:[], messages:[{messageId:role,role,body,attachments:[]}]}}));
        assert.ok(html.includes(expected));
    }
    const html = renderToStaticMarkup(createElement(MessageTimeline, {...props,
        snapshot:{messages:[], decisions:[],runs:[{runId:'run',state:'RUNNING'}]},
        tail:{runId:'run',text:body,steps:[]}}));
    assert.ok(html.includes(expected));
});

test('long option labels, questions and multiline descriptions survive snapshot-to-DOM rendering', () => {
    const question = '完整问题' + 'LongQuestion'.repeat(100);
    const label = '完整中文方案'.repeat(100);
    const description = '第一行\n第二行\nhttps://example.com/' + 'longpath'.repeat(100);
    for (const form of [true, false]) {
        const options = [{id:'one',label,description}];
        const decision = JSON.parse(JSON.stringify({decisionId:'long',runId:'r',kind:'question',
            deliveryState:'QUEUED',question,options:form ? [] : options,
            questions:form ? [{id:'q',question,options}] : []}));
        const html = renderToStaticMarkup(createElement(DecisionCard, {decision,busy:false,
            fields:form ? {answers:{q:{optionId:'one'}}} : {answers:{},optionId:'one'},
            onField(){},async onAnswer(){}}));
        assert.ok(html.includes(question));
        assert.ok(html.includes(label));
        assert.ok(html.includes(description));
        assert.match(html, /role="radio" aria-checked="true"/);
    }
});
