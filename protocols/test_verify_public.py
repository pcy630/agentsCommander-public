"""Behavioral checks for the public fixture closure (real CLI and temporary files)."""
import copy
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name('verify_public.py')


class VerifyPublicTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.public = self.root / 'protocols/public'
        self.file = self.public / 'fixtures/codex/turn.json'
        self.file.parent.mkdir(parents=True)
        self.file.write_bytes(b'{"frames": []}\n')
        self.manifest = {
            'manifest_version': 1,
            'copyright': 'Copyright 2026 cyPeng',
            'license': 'Apache-2.0',
            'providers': [
                {'id': 'codex', 'version': '0.162.1',
                 'references': ['https://github.com/openai/codex/tree/092d3acd6bec3e3a14bdc7e7a2810ab628ab759d']},
                {'id': 'codebuddy', 'version': '2.164.0',
                 'references': ['https://registry.npmjs.org/@tencent-ai/codebuddy-code/-/codebuddy-code-2.164.0.tgz']},
                {'id': 'acp', 'version': '1.4.0',
                 'references': ['https://registry.npmjs.org/@agentclientprotocol/sdk/-/sdk-1.4.0.tgz']},
                {'id': 'dsh', 'version': '0.2.1-rc.5',
                 'references': ['https://registry.npmjs.org/@deepseek-ai/dsh/-/dsh-0.2.1-rc.5.tgz']},
            ],
            'fixtures': [{'path': 'protocols/public/fixtures/codex/turn.json',
                          'sha256': hashlib.sha256(self.file.read_bytes()).hexdigest(),
                          'bytes': len(self.file.read_bytes()),
                          'provenance': {'kind': 'first-party-synthetic', 'author': 'cyPeng',
                                         'purpose': 'Test turn lifecycle without a live agent.'}}],
        }

    def run_check(self):
        (self.public / 'manifest.json').write_text(json.dumps(self.manifest), encoding='utf-8')
        return subprocess.run([sys.executable, str(SCRIPT), '--root', str(self.root)],
                              text=True, capture_output=True)

    def assertRejected(self, expected):
        result = self.run_check()
        self.assertNotEqual(0, result.returncode, result.stdout)
        self.assertIn(expected, result.stderr)

    def test_valid_exact_fixture_closure_passes(self):
        result = self.run_check()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('PASS 1 public fixture', result.stdout)

    def test_missing_or_extra_manifest_metadata_is_rejected(self):
        for key in ('manifest_version', 'copyright', 'license', 'providers', 'fixtures'):
            with self.subTest(key=key):
                saved = self.manifest.pop(key)
                self.assertRejected('manifest fields')
                self.manifest[key] = saved
        self.manifest['capture'] = 'private'
        self.assertRejected('manifest fields')

    def test_missing_or_extra_fixture_metadata_is_rejected(self):
        entry = self.manifest['fixtures'][0]
        for key in tuple(entry):
            with self.subTest(key=key):
                saved = entry.pop(key)
                self.assertRejected('fixture fields')
                entry[key] = saved
        entry['source_evidence'] = '.local/capture.json'
        self.assertRejected('fixture fields')

    def test_non_synthetic_or_incomplete_provenance_is_rejected(self):
        entry = self.manifest['fixtures'][0]
        entry['provenance']['kind'] = 'capture'
        self.assertRejected('provenance')
        entry['provenance']['kind'] = 'first-party-synthetic'
        entry['provenance']['purpose'] = ''
        self.assertRejected('provenance')
        entry['provenance']['purpose'] = 'test'
        entry['provenance']['extra'] = True
        self.assertRejected('provenance')

    def test_incorrect_hash_or_byte_count_is_rejected(self):
        entry = self.manifest['fixtures'][0]
        entry['sha256'] = '0' * 64
        self.assertRejected('SHA256')
        entry['sha256'] = hashlib.sha256(self.file.read_bytes()).hexdigest()
        entry['bytes'] += 1
        self.assertRejected('byte count')

    def test_unapproved_private_and_noncanonical_paths_are_rejected(self):
        for path in ('protocols/codex/captures/private.json', '.local/capture.json',
                     'protocols/public/fixtures/../private.json', '/tmp/fixture.json',
                     'protocols/public/fixtures/codex//turn.json',
                     'protocols/public/fixtures/codex/turn.json:stream',
                     'protocols\\public\\fixtures\\codex\\turn.json',
                     'protocols/public/fixtures/codex/turn.py'):
            with self.subTest(path=path):
                self.manifest['fixtures'][0]['path'] = path
                self.assertRejected('fixture path')

    def test_missing_unlisted_or_duplicate_fixture_is_rejected(self):
        self.file.unlink()
        self.assertRejected('missing fixture')
        self.file.write_bytes(b'{"frames": []}\n')
        extra = self.file.with_name('extra.json')
        extra.write_text('{}')
        self.assertRejected('unlisted fixture')
        extra.unlink()
        self.manifest['fixtures'].append(copy.deepcopy(self.manifest['fixtures'][0]))
        self.assertRejected('duplicate fixture')

    def test_wrong_provider_pin_or_unofficial_reference_is_rejected(self):
        self.manifest['providers'][0]['version'] = 'latest'
        self.assertRejected('provider')
        self.manifest['providers'][0]['version'] = '0.162.1'
        self.manifest['providers'][0]['references'] = ['https://example.com/reference']
        self.assertRejected('reference')

    def test_the_dsh_pin_is_the_fixed_release_and_not_a_moving_tag(self):
        dsh = self.manifest['providers'][3]
        self.assertEqual('dsh', dsh['id'])
        for version in ('latest', '0.2.1', '0.2.0-rc.2', '^0.2.1-rc.5'):
            with self.subTest(version=version):
                dsh['version'] = version
                self.assertRejected('provider')
        dsh['version'] = '0.2.1-rc.5'
        for reference in ('https://example.com/dsh-0.2.1-rc.5.tgz',
                          'http://registry.npmjs.org/@deepseek-ai/dsh/-/dsh-0.2.1-rc.5.tgz',
                          'https://user:secret@registry.npmjs.org/@deepseek-ai/dsh/-/dsh-0.2.1-rc.5.tgz',
                          'https://registry.npmjs.org:8443/@deepseek-ai/dsh/-/dsh-0.2.1-rc.5.tgz'):
            with self.subTest(reference=reference):
                dsh['references'] = [reference]
                self.assertRejected('reference')
        dsh['references'] = ['https://registry.npmjs.org/@deepseek-ai/dsh/-/dsh-0.2.1-rc.5.tgz']
        self.assertEqual(0, self.run_check().returncode)

    def test_a_dsh_fixture_is_an_approved_public_path(self):
        fixture = self.public / 'fixtures/dsh/acp-initialize.json'
        fixture.parent.mkdir(parents=True)
        fixture.write_bytes(b'{"frames": []}\n')
        self.manifest['fixtures'].append({
            'path': 'protocols/public/fixtures/dsh/acp-initialize.json',
            'sha256': hashlib.sha256(fixture.read_bytes()).hexdigest(),
            'bytes': len(fixture.read_bytes()),
            'provenance': {'kind': 'first-party-synthetic', 'author': 'cyPeng',
                           'purpose': 'Synthetic initialize exchange.'}})
        result = self.run_check()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('PASS 2 public fixture', result.stdout)

    def test_an_unlisted_dsh_fixture_is_still_rejected(self):
        extra = self.public / 'fixtures/dsh/captured-session.json'
        extra.parent.mkdir(parents=True)
        extra.write_bytes(b'{"frames": []}')
        self.assertRejected('unlisted fixture')
        for path in ('protocols/public/fixtures/dsh/Captured.json',
                     'protocols/public/fixtures/dsh/capture_1.json',
                     'protocols/public/fixtures/dsh/../private.json'):
            with self.subTest(path=path):
                self.manifest['fixtures'][0]['path'] = path
                self.assertRejected('fixture path')

    def test_invalid_json_and_duplicate_json_keys_are_rejected_even_with_matching_hash(self):
        for data in (b'{', b'{"id":1,"id":2}', b'{"value":NaN}'):
            with self.subTest(data=data):
                self.file.write_bytes(data)
                self.manifest['fixtures'][0]['sha256'] = hashlib.sha256(data).hexdigest()
                self.manifest['fixtures'][0]['bytes'] = len(data)
                self.assertRejected('JSON')

    def test_symlink_fixture_and_parent_are_rejected(self):
        target = self.root / 'outside.json'
        target.write_bytes(self.file.read_bytes())
        self.file.unlink()
        try:
            self.file.symlink_to(target)
        except OSError as error:
            self.skipTest('platform cannot create symbolic links: ' + str(error))
        self.assertRejected('symlink')
        self.file.unlink()
        self.file.parent.rmdir()
        self.file.parent.symlink_to(self.root, target_is_directory=True)
        self.assertRejected('symlink')

    def test_manifest_symlink_and_duplicate_metadata_key_are_rejected(self):
        self.run_check()
        manifest = self.public / 'manifest.json'
        target = self.root / 'manifest.json'
        target.write_bytes(manifest.read_bytes())
        manifest.unlink()
        try:
            manifest.symlink_to(target)
        except OSError as error:
            self.skipTest('platform cannot create symbolic links: ' + str(error))
        result = subprocess.run([sys.executable, str(SCRIPT), '--root', str(self.root)], text=True, capture_output=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn('symlink', result.stderr)
        manifest.unlink()
        manifest.write_text('{"manifest_version":1,"manifest_version":1}', encoding='utf-8')
        result = subprocess.run([sys.executable, str(SCRIPT), '--root', str(self.root)], text=True, capture_output=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn('JSON', result.stderr)


if __name__ == '__main__':
    unittest.main()
