"""Verify the exact public synthetic fixture closure without network access or agents."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
from urllib.parse import urlparse

PINS = {'codex': '0.162.1', 'codebuddy': '2.164.0', 'acp': '1.4.0', 'dsh': '0.2.1-rc.5'}
REFERENCE_HOSTS = {'codex': {'github.com', 'developers.openai.com', 'registry.npmjs.org'},
                   'codebuddy': {'registry.npmjs.org', 'www.codebuddy.ai', 'codebuddy.ai'},
                   'acp': {'registry.npmjs.org', 'agentclientprotocol.com', 'github.com'},
                   'dsh': {'registry.npmjs.org', 'github.com'}}
FIXTURE_PATH = re.compile(r'protocols/public/fixtures/(codex|codebuddy|parity|dsh)/[a-z0-9][a-z0-9-]*\.jsonl?\Z')


def require(condition, message):
    if not condition:
        raise ValueError(message)


def exact_fields(value, fields, label):
    require(isinstance(value, dict) and set(value) == set(fields), label + ' fields do not match the public contract')


def nonempty(value):
    return isinstance(value, str) and bool(value.strip())


def reject_links(path):
    require(not path.is_symlink() and not getattr(path, 'is_junction', lambda: False)(), 'symlink/junction is forbidden: ' + str(path))


def checked_path(root, relative):
    path = root
    reject_links(path)
    for part in relative.split('/'):
        path = path / part
        reject_links(path)
    return path


def parse_json(data):
    def unique(pairs):
        obj = {}
        for key, value in pairs:
            require(key not in obj, 'JSON duplicate key: ' + key)
            obj[key] = value
        return obj

    def invalid_constant(value):
        raise ValueError('JSON non-finite number: ' + value)

    try:
        return json.loads(data, object_pairs_hook=unique, parse_constant=invalid_constant)
    except (UnicodeError, json.JSONDecodeError) as error:
        raise ValueError('JSON parse failure: ' + str(error)) from error


def verify(root):
    root = root.absolute()
    manifest_path = checked_path(root, 'protocols/public/manifest.json')
    manifest = parse_json(manifest_path.read_bytes())
    exact_fields(manifest, ('manifest_version', 'copyright', 'license', 'providers', 'fixtures'), 'manifest')
    require(type(manifest['manifest_version']) is int and manifest['manifest_version'] == 1, 'unsupported manifest version')
    require(manifest['copyright'] == 'Copyright 2026 cyPeng', 'unexpected first-party copyright')
    require(manifest['license'] == 'Apache-2.0', 'unexpected first-party license')
    providers = manifest['providers']
    require(isinstance(providers, list) and len(providers) == len(PINS), 'provider set must contain the fixed pins')
    seen_providers = set()
    for provider in providers:
        exact_fields(provider, ('id', 'version', 'references'), 'provider')
        identifier = provider['id']
        require(isinstance(identifier, str) and identifier in PINS and identifier not in seen_providers,
                'unknown or duplicate provider')
        seen_providers.add(identifier)
        require(provider['version'] == PINS[identifier], 'provider version must be pinned: ' + identifier)
        references = provider['references']
        require(isinstance(references, list) and references, 'provider reference list is required')
        for reference in references:
            require(nonempty(reference), 'provider reference must be a URL')
            url = urlparse(reference)
            require(url.scheme == 'https' and url.hostname in REFERENCE_HOSTS[identifier]
                    and not url.username and not url.password and url.port in (None, 443),
                    'provider reference must use an official HTTPS host')
    entries = manifest['fixtures']
    require(isinstance(entries, list) and entries, 'fixture list must not be empty')
    expected = set()
    for entry in entries:
        exact_fields(entry, ('path', 'sha256', 'bytes', 'provenance'), 'fixture')
        name = entry['path']
        require(isinstance(name, str) and FIXTURE_PATH.fullmatch(name), 'unapproved fixture path: ' + str(name))
        require(name not in expected, 'duplicate fixture: ' + name)
        expected.add(name)
        provenance = entry['provenance']
        exact_fields(provenance, ('kind', 'author', 'purpose'), 'provenance')
        require(provenance['kind'] == 'first-party-synthetic' and provenance['author'] == 'cyPeng'
                and nonempty(provenance['purpose']), 'invalid synthetic provenance: ' + name)
        require(isinstance(entry['sha256'], str) and re.fullmatch('[0-9a-f]{64}', entry['sha256']),
                'invalid SHA256: ' + name)
        require(type(entry['bytes']) is int and entry['bytes'] > 0, 'invalid byte count: ' + name)
        path = checked_path(root, name)
        require(path.is_file(), 'missing fixture: ' + name)
        data = path.read_bytes()
        require(len(data) == entry['bytes'], 'byte count mismatch: ' + name)
        require(hashlib.sha256(data).hexdigest() == entry['sha256'], 'SHA256 mismatch: ' + name)
        if name.endswith('.jsonl'):
            require(data.splitlines(), 'JSONL fixture must have frames: ' + name)
            for line in data.splitlines():
                parse_json(line)
        else:
            parse_json(data)
    actual = set()
    fixture_root = checked_path(root, 'protocols/public/fixtures')

    def walk(directory):
        for path in directory.iterdir():
            reject_links(path)
            if path.is_dir():
                walk(path)
            else:
                require(path.is_file(), 'non-regular fixture: ' + str(path))
                actual.add(path.relative_to(root).as_posix())

    walk(fixture_root)
    require(actual == expected, 'unlisted fixture: ' + ', '.join(sorted(actual - expected)))
    return len(expected)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', required=True, type=Path, help='repository or exported source root')
    args = parser.parse_args()
    try:
        count = verify(args.root)
    except (OSError, ValueError) as error:
        print('FAIL public fixtures: ' + str(error), file=sys.stderr)
        return 1
    print(f'PASS {count} public fixtures: exact paths, SHA256, bytes, JSON and synthetic provenance')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
