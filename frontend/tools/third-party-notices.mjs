import { readFile, readdir, realpath } from 'node:fs/promises';
import path from 'node:path';

const licenseFile = /^(?:licen[cs]e|copying)(?:\.(?:txt|md))?$/i;
const noticeFile = /^notice(?:\.(?:txt|md))?$/i;
const compare = (a, b) => a < b ? -1 : a > b ? 1 : 0;
const vendoredNoticeFile = new URL('../src/api/runtime/THIRD_PARTY_NOTICES.json', import.meta.url);
const expectedVendoredPackages = new Map([['ajv', '8.20.0'], ['ajv-formats', '3.0.1']]);

// The final node_modules boundary also handles scoped packages and pnpm's nested store paths.
// Do not walk above that package: an ancestor's license cannot cover a dependency.
function packageDirectory(id) {
    if (id.includes('\0')) return null;
    const filename = id.split('?')[0].replaceAll('\\', '/');
    if (!path.isAbsolute(filename)) return null;
    const marker = '/node_modules/';
    const boundary = filename.lastIndexOf(marker);
    if (boundary < 0) return null;
    const parts = filename.slice(boundary + marker.length).split('/');
    const count = parts[0].startsWith('@') ? 2 : 1;
    return filename.slice(0, boundary + marker.length) + parts.slice(0, count).join('/');
}

async function packageNotices(directory) {
    const manifest = JSON.parse(await readFile(path.join(directory, 'package.json'), 'utf8'));
    if (!manifest.name || !manifest.version) {
        throw new Error('Bundled dependency package.json must contain a name and version');
    }
    const identity = `${manifest.name}@${manifest.version}`;
    const files = (await readdir(directory, { withFileTypes: true }))
        .filter(entry => entry.isFile() && (licenseFile.test(entry.name) || noticeFile.test(entry.name)))
        .map(entry => entry.name).sort(compare);
    if (!files.some(name => licenseFile.test(name))) {
        throw new Error(`${identity}: missing applicable license/notice text`);
    }
    const notices = [];
    for (const filename of files) {
        const text = await readFile(path.join(directory, filename), 'utf8');
        if (!text.trim()) throw new Error(`${identity}: empty license/notice file ${filename}`);
        notices.push({ filename, text });
    }
    return { identity, notices };
}

/** The generated runtime helpers are source copies; their exact package notices are generated from node_modules. */
async function vendoredNotices() {
    const raw = await readFile(vendoredNoticeFile, 'utf8').catch(() => {
        throw new Error('VENDORED_NOTICE_MISSING: generated THIRD_PARTY_NOTICES.json is absent');
    });
    const data = JSON.parse(raw);
    if (data.schemaVersion !== 1 || !Array.isArray(data.packages) || data.packages.length !== expectedVendoredPackages.size) {
        throw new Error('VENDORED_NOTICE_INVALID: package notice manifest shape is invalid');
    }
    const entries = [];
    for (const [name, version] of expectedVendoredPackages) {
        const entry = data.packages.find(item => item?.name === name && item?.version === version);
        if (!entry || typeof entry.licenseFile !== 'string' || !entry.licenseFile
            || typeof entry.licenseText !== 'string' || !entry.licenseText.trim()) {
            throw new Error(`VENDORED_NOTICE_MISSING: ${name}@${version}`);
        }
        entries.push({ identity: `${name}@${version}`,
            notices: [{filename: entry.licenseFile, text: entry.licenseText}] });
    }
    return entries;
}

/** Retain notices only for dependency modules present in emitted production chunks. */
export function thirdPartyNotices() {
    return {
        name: 'third-party-notices',
        apply: 'build',
        async generateBundle(_options, bundle) {
            const directories = new Set();
            for (const chunk of Object.values(bundle)) {
                if (chunk.type !== 'chunk') continue;
                for (const id of chunk.moduleIds) {
                    const directory = packageDirectory(id);
                    if (directory) directories.add(await realpath(directory));
                }
            }
            // A package may appear through multiple modules, chunks or identical installations.
            const packages = new Map();
            for (const directory of directories) {
                const entry = await packageNotices(directory);
                packages.set(JSON.stringify(entry), entry);
            }
            // The generated runtime helpers ship in this package even when the current App entry does not
            // import them; their exact notices must still accompany the distribution.
            const known = new Set([...packages.values()].map(entry => entry.identity));
            for (const entry of await vendoredNotices()) {
                if (!known.has(entry.identity)) {
                    packages.set(JSON.stringify(entry), entry);
                    known.add(entry.identity);
                }
            }
            const ordered = [...packages.entries()].sort(([a], [b]) => compare(a, b));
            let source = 'Third-party licenses for dependencies bundled in this distribution.\n';
            for (const [, entry] of ordered) {
                source += `\n===== ${entry.identity} =====\n`;
                for (const { filename, text } of entry.notices) {
                    // Add framing outside the original text; preserve its whitespace and line endings.
                    source += `\n--- ${filename} ---\n${text}\n`;
                }
            }
            this.emitFile({ type: 'asset', fileName: 'THIRD_PARTY_LICENSES.txt', source });
        },
    };
}
