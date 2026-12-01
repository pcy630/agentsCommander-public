import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { build } from 'vite';
import { thirdPartyNotices } from '../tools/third-party-notices.mjs';

async function fixture(t) {
    const root = await mkdtemp(path.join(tmpdir(), 'bundled-notices-'));
    t.after(() => rm(root, { recursive: true, force: true }));
    async function file(relative, content) {
        const target = path.join(root, relative);
        await mkdir(path.dirname(target), { recursive: true });
        await writeFile(target, content);
        return target;
    }
    await file('package.json', JSON.stringify({ name: 'private-project', version: '1.0.0', type: 'module' }));
    async function dependency(name, version, notices = {}, prefix = 'node_modules') {
        const directory = `${prefix}/${name}`;
        await file(`${directory}/package.json`, JSON.stringify({ name, version, type: 'module' }));
        await file(`${directory}/index.js`, `export default ${JSON.stringify(name)};`);
        for (const [filename, text] of Object.entries(notices)) await file(`${directory}/${filename}`, text);
        return directory;
    }
    async function bundle(entries, extraPlugins = []) {
        const result = await build({
            root, configFile: false, logLevel: 'silent',
            plugins: [...extraPlugins, thirdPartyNotices()],
            build: { write: false, minify: false, rollupOptions: { input: entries.map(entry => path.join(root, entry)) } },
        });
        return result.output.find(item => item.type === 'asset' && item.fileName === 'THIRD_PARTY_LICENSES.txt')?.source;
    }
    return { root, file, dependency, bundle };
}

// Removing notice emission, trimming its text, or scanning all installed dependencies breaks this case.
test('emits exact bundled license and NOTICE texts while excluding unused packages and project modules', async t => {
    const f = await fixture(t);
    const license = 'MIT License\r\n\r\nCopyright (c) Fixture Owner\r\n  preserve spaces  \r\n';
    const notice = 'Additional copyright: Another Owner\nNo final newline';
    await f.dependency('used', '2.0.0', { 'LICENSE.txt': license, NOTICE: notice });
    await f.dependency('unused-without-license', '9.0.0');
    await f.file('entry.js', "import used from './node_modules/used/index.js'; console.log(used);");
    const source = await f.bundle(['entry.js']);
    assert.equal(typeof source, 'string', 'the production bundle must contain its notices asset');
    assert.ok(source.includes('used@2.0.0'));
    assert.ok(source.includes(license), 'license bytes, whitespace and line endings are preserved');
    assert.ok(source.includes(notice));
    assert.ok(!source.includes('unused-without-license'));
    assert.ok(!source.includes('private-project'));
    assert.ok(!source.includes(f.root));
    assert.ok(!source.includes(f.root.replaceAll('\\', '/')));
});

// Repeating a package per module/chunk or sorting by filesystem traversal breaks this case.
test('deduplicates packages across chunks and emits deterministic name/version order', async t => {
    const f = await fixture(t);
    await f.dependency('zebra', '1.0.0', { license: 'Zebra copyright\n' });
    await f.dependency('alpha', '3.0.0', { COPYING: 'Alpha copyright\n' });
    await f.file('node_modules/zebra/second.js', 'export default 2;');
    await f.file('first.js', "import z from './node_modules/zebra/index.js'; import a from './node_modules/alpha/index.js'; console.log(z, a);");
    await f.file('second.js', "import z from './node_modules/zebra/second.js'; console.log(z);");
    const source = await f.bundle(['first.js', 'second.js']);
    assert.equal(typeof source, 'string');
    assert.equal(source.split('zebra@1.0.0').length - 1, 1);
    assert.equal(source.split('Zebra copyright').length - 1, 1);
    assert.ok(source.indexOf('alpha@3.0.0') < source.indexOf('zebra@1.0.0'));
    assert.equal(await f.bundle(['second.js', 'first.js']), source);
});

// Resolving the scope directory, pnpm store directory, or a nested type-only manifest breaks this case.
test('resolves scoped pnpm packages at their package root and skips virtual modules', async t => {
    const f = await fixture(t);
    const directory = await f.dependency('@scope/library', '4.1.0', { 'LICENSE.md': 'Scoped copyright\n' }, 'node_modules/.pnpm/@scope+library@4.1.0/node_modules');
    await f.file(`${directory}/dist/package.json`, '{"type":"module"}');
    await f.file(`${directory}/dist/main.js`, 'export default function read() { return Date.now(); }');
    await f.file('entry.js', `import n from './${directory}/dist/main.js'; import v from 'virtual-fixture'; console.log(n(), v);`);
    const source = await f.bundle(['entry.js'], [{
        name: 'virtual-fixture',
        resolveId(id) { if (id === 'virtual-fixture') return '\0virtual/node_modules/missing-notice/index.js'; },
        load(id) { if (id.startsWith('\0virtual/')) return 'console.log("virtual fixture"); export default 10;'; },
    }]);
    assert.equal(typeof source, 'string');
    assert.ok(source.includes('@scope/library@4.1.0'), source);
    assert.ok(source.includes('Scoped copyright\n'));
    assert.ok(!source.includes('missing-notice'));
});

// Accepting an SPDX label alone, or walking upward to the project's license, breaks this case.
test('fails the build when an actually bundled package has no license text', async t => {
    const f = await fixture(t);
    await f.dependency('missing-notice', '1.2.3');
    await f.file('LICENSE', 'Project license must not cover dependencies');
    await f.file('entry.js', "import value from './node_modules/missing-notice/index.js'; console.log(value);");
    await assert.rejects(f.bundle(['entry.js']), /missing-notice@1\.2\.3.*(?:license|notice)/i);
});
