import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]

FAKE_GH = r'''#!/usr/bin/env python3
import json, os, pathlib, sys, zipfile

args = sys.argv[1:]
root = pathlib.Path(os.environ['FAKE_STATE'])
mode = os.environ['FAKE_MODE']
endpoint = args[1] if len(args) >= 2 and args[0] == 'api' else ''

if '/artifacts?per_page=' in endpoint:
    polls_file = root / 'polls'
    polls = int(polls_file.read_text()) + 1 if polls_file.exists() else 1
    polls_file.write_text(str(polls))
    if mode in ('ready-on-second-poll', 'build-succeeded-before-artifact') and polls >= 2:
        print(json.dumps({'artifacts': [{'id': 42, 'name': 'e2e-debug-apk-abc', 'expired': False}]}))
    elif mode in ('zip-404-then-ok', 'zip-missing-apk'):
        print(json.dumps({'artifacts': [{'id': 42, 'name': 'e2e-debug-apk-abc', 'expired': False}]}))
    elif mode == 'expired-only':
        print(json.dumps({'artifacts': [{'id': 41, 'name': 'e2e-debug-apk-abc', 'expired': True}]}))
    else:
        print(json.dumps({'artifacts': []}))
elif endpoint.endswith('/artifacts/42/zip'):
    if mode == 'zip-404-then-ok':
        zf_file = root / 'zip_attempts'
        attempts = int(zf_file.read_text()) + 1 if zf_file.exists() else 1
        zf_file.write_text(str(attempts))
        if attempts == 1:
            sys.exit('gh: Not Found (HTTP 404)')
    with zipfile.ZipFile(sys.stdout.buffer, 'w') as zf:
        if mode == 'zip-missing-apk':
            zf.writestr('other.txt', b'not-an-apk')
        else:
            zf.writestr('app-debug.apk', b'fake-apk-bytes')
elif '/jobs?per_page=' in endpoint:
    if mode == 'build-failed':
        print(json.dumps({'jobs': [{'name': 'Build debug APK', 'status': 'completed', 'conclusion': 'failure'}]}))
    elif mode == 'build-succeeded-before-artifact':
        print(json.dumps({'jobs': [{'name': 'Build debug APK', 'status': 'completed', 'conclusion': 'success'}]}))
    else:
        print(json.dumps({'jobs': [{'name': 'Build debug APK', 'status': 'in_progress', 'conclusion': None}]}))
else:
    sys.exit(f'unexpected gh call: {args}')
'''


class WaitForApkTest(unittest.TestCase):
    def run_wait(self, mode, timeout=5):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, source in [
                ('gh', FAKE_GH),
                ('sleep', '#!/bin/sh\nexit 0\n'),
            ]:
                path = root / name
                path.write_text(source)
                path.chmod(0o755)
            out_dir = root / 'out'
            env = dict(
                os.environ,
                PATH=f'{root}:{os.environ["PATH"]}',
                FAKE_STATE=directory,
                FAKE_MODE=mode,
                GITHUB_REPOSITORY='Zangetsu101/android-pass-store',
                GITHUB_RUN_ID='12345',
                APK_ARTIFACT_NAME='e2e-debug-apk-abc',
                APK_OUTPUT_DIR=str(out_dir),
                WAIT_TIMEOUT_SECONDS=str(timeout),
                POLL_INTERVAL_SECONDS='0',
            )
            result = subprocess.run(
                ['bash', str(ROOT / 'e2e/scripts/wait-for-apk.sh')],
                env=env,
                capture_output=True,
                text=True,
            )
            apk = out_dir / 'app-debug.apk'
            apk_bytes = apk.read_bytes() if apk.exists() else None
            return result, apk_bytes

    def test_polls_until_artifact_is_ready_and_extracts_apk(self):
        result, apk_bytes = self.run_wait('ready-on-second-poll')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(apk_bytes, b'fake-apk-bytes')

    def test_fails_immediately_when_build_job_fails(self):
        result, apk_bytes = self.run_wait('build-failed')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Build job', result.stderr)
        self.assertIsNone(apk_bytes)

    def test_retries_when_artifact_zip_is_not_finalized_yet(self):
        result, apk_bytes = self.run_wait('zip-404-then-ok')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(apk_bytes, b'fake-apk-bytes')

    def test_times_out_when_only_expired_artifact_exists(self):
        result, _ = self.run_wait('expired-only', timeout=0)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Timed out', result.stderr)

    def test_keeps_polling_when_build_job_succeeds_before_artifact_is_listed(self):
        result, apk_bytes = self.run_wait('build-succeeded-before-artifact')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(apk_bytes, b'fake-apk-bytes')

    def test_times_out_when_artifact_zip_lacks_apk(self):
        result, apk_bytes = self.run_wait('zip-missing-apk', timeout=0)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Timed out', result.stderr)
        self.assertIsNone(apk_bytes)


if __name__ == '__main__':
    unittest.main()
