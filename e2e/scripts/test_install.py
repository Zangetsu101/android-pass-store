"""Exercise the fixture key pushes in install.sh without a device or network."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]

# adb printed this error in CI run 48604010714, when the emulator had just booted.
# The pass_e2e emulator printed it once right after the first unlock, too.
STORAGE_ERROR = "adb: error: failed to copy '%s' to '%s': remote couldn't create file: Operation not permitted"

# The pass_e2e emulator printed this error after a cold boot, before the first unlock.
LOCKED_ERROR = "adb: error: failed to copy '%s' to '%s': remote secure_mkdirs() failed: No such file or directory"

ADB = r'''#!/usr/bin/env python3
import os, pathlib, sys
args = sys.argv[1:]
root = pathlib.Path(os.environ['FAKE_DEVICE'])
with (root / 'calls').open('a') as log:
    log.write(' '.join(args) + '\n')
if args[:1] == ['push']:
    failures = root / 'push-failures'
    count = int(failures.read_text()) if failures.exists() else 0
    if os.environ.get('FAKE_PUSH_ERROR') == 'offline':
        sys.exit('adb: device offline')
    if os.environ.get('FAKE_PUSH_ERROR') == 'locked':
        sys.exit(os.environ['FAKE_LOCKED_ERROR'] % (args[1], args[2]))
    if count < int(os.environ['FAKE_STORAGE_FAILURES']):
        failures.write_text(str(count + 1))
        sys.exit(os.environ['FAKE_STORAGE_ERROR'] % (args[1], args[2]))
'''

CURL = r'''#!/usr/bin/env python3
import pathlib, sys
pathlib.Path(sys.argv[sys.argv.index('-o') + 1]).write_text('key')
'''


class InstallTest(unittest.TestCase):
    def run_install(self, storage_failures, push_error=''):
        with tempfile.TemporaryDirectory() as directory:
            fake_dir = Path(directory)
            for name, source in [('adb', ADB), ('curl', CURL), ('sleep', '#!/bin/sh\nexit 0\n')]:
                path = fake_dir / name
                path.write_text(source)
                path.chmod(0o755)
            script = fake_dir / 'workspace/e2e/scripts/install.sh'
            script.parent.mkdir(parents=True)
            script.write_text((ROOT / 'e2e/scripts/install.sh').read_text())
            env = dict(os.environ, PATH=f'{fake_dir}:{os.environ["PATH"]}',
                       FAKE_DEVICE=directory, FAKE_STORAGE_FAILURES=str(storage_failures),
                       FAKE_PUSH_ERROR=push_error, FAKE_STORAGE_ERROR=STORAGE_ERROR,
                       FAKE_LOCKED_ERROR=LOCKED_ERROR,
                       ANDROID_SERIAL='emulator-test')
            result = subprocess.run(['bash', str(script)],
                                    env=env, capture_output=True, text=True)
            return result, (fake_dir / 'calls').read_text()

    @staticmethod
    def pushed_keys(calls):
        return [line.split()[1].rsplit('/', 1)[1] for line in calls.splitlines() if line.startswith('push ')]

    def test_pushes_wait_until_storage_accepts_writes(self):
        result, calls = self.run_install(storage_failures=3)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.pushed_keys(calls), ['test-key.asc'] * 4 + ['test-key-auth.asc'])
        self.assertIn('install -r app/build/outputs/apk/debug/app-debug.apk', calls.splitlines())

    def test_last_attempt_can_succeed(self):
        result, calls = self.run_install(storage_failures=29)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.pushed_keys(calls), ['test-key.asc'] * 30 + ['test-key-auth.asc'])

    def test_storage_that_never_accepts_writes_fails_after_the_limit(self):
        result, calls = self.run_install(storage_failures=30)
        self.assertEqual(result.returncode, 1)
        self.assertEqual(self.pushed_keys(calls), ['test-key.asc'] * 30)
        self.assertIn('for 60 seconds', result.stderr)
        self.assertNotIn('install -r', calls)

    def test_locked_storage_fails_at_once_with_the_unlock_hint(self):
        result, calls = self.run_install(storage_failures=0, push_error='locked')
        self.assertEqual(result.returncode, 1)
        self.assertEqual(self.pushed_keys(calls), ['test-key.asc'])
        self.assertIn('locksettings verify --old 1234', result.stderr)
        self.assertNotIn('install -r', calls)

    def test_other_push_errors_fail_at_once(self):
        result, calls = self.run_install(storage_failures=0, push_error='offline')
        self.assertEqual(result.returncode, 1)
        self.assertEqual(self.pushed_keys(calls), ['test-key.asc'])
        self.assertIn('device offline', result.stderr)
        self.assertNotIn('locksettings', result.stderr)


if __name__ == '__main__':
    unittest.main()
