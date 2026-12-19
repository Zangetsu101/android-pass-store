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
ready_on_poll = int(os.environ.get('FAKE_READY_ON_POLL', '0'))
endpoint = args[1] if len(args) >= 2 and args[0] == 'api' else ''

if '/artifacts?per_page=' in endpoint:
    polls_file = root / 'polls'
    polls = int(polls_file.read_text()) + 1 if polls_file.exists() else 1
    polls_file.write_text(str(polls))
    if ready_on_poll and polls >= ready_on_poll:
        print(json.dumps({'artifacts': [{'id': 42, 'name': 'e2e-debug-apk-abc', 'expired': False}]}))
    elif mode in ('ready-on-second-poll', 'build-succeeded-before-artifact') and polls >= 2:
        print(json.dumps({'artifacts': [{'id': 42, 'name': 'e2e-debug-apk-abc', 'expired': False}]}))
    elif mode == 'unrelated-noise':
        if polls >= 3:
            print(json.dumps({'artifacts': [
                {'id': 40, 'name': 'unrelated-artifact', 'expired': False},
                {'id': 42, 'name': 'e2e-debug-apk-abc', 'expired': False},
            ]}))
        else:
            print(json.dumps({'artifacts': [{'id': 40, 'name': 'unrelated-artifact', 'expired': False}]}))
    elif mode in ('zip-404-then-ok', 'zip-corrupt-then-ok', 'zip-missing-apk'):
        print(json.dumps({'artifacts': [{'id': 42, 'name': 'e2e-debug-apk-abc', 'expired': False}]}))
    elif mode == 'expired-only':
        print(json.dumps({'artifacts': [{'id': 41, 'name': 'e2e-debug-apk-abc', 'expired': True}]}))
    else:
        print(json.dumps({'artifacts': []}))
elif endpoint.endswith('/artifacts/42/zip'):
    zf_file = root / 'zip_attempts'
    attempts = int(zf_file.read_text()) + 1 if zf_file.exists() else 1
    zf_file.write_text(str(attempts))
    if mode == 'zip-404-then-ok' and attempts == 1:
        sys.exit('gh: Not Found (HTTP 404)')
    if mode == 'zip-corrupt-then-ok' and attempts == 1:
        sys.stdout.buffer.write(b'not-a-valid-zip')
        sys.exit(0)
    with zipfile.ZipFile(sys.stdout.buffer, 'w') as zf:
        if mode == 'zip-missing-apk':
            zf.writestr('other.txt', b'not-an-apk')
        else:
            zf.writestr('app-debug.apk', b'fake-apk-bytes')
elif '/jobs?per_page=' in endpoint:
    polls = int((root / 'polls').read_text()) if (root / 'polls').exists() else 1
    if mode == 'build-failed':
        print(json.dumps({'jobs': [{'name': 'Build debug APK', 'status': 'completed', 'conclusion': 'failure'}]}))
    elif mode == 'custom-build-failed':
        print(json.dumps({'jobs': [{'name': 'Custom APK build', 'status': 'completed', 'conclusion': 'failure'}]}))
    elif mode == 'build-succeeded-before-artifact':
        print(json.dumps({'jobs': [{'name': 'Build debug APK', 'status': 'completed', 'conclusion': 'success'}]}))
    elif mode == 'unrelated-noise':
        if polls == 1:
            print(json.dumps({'jobs': [{'name': 'Other job', 'status': 'completed', 'conclusion': 'failure'}]}))
        else:
            print(json.dumps({'jobs': []}))
    else:
        print(json.dumps({'jobs': [{'name': 'Build debug APK', 'status': 'in_progress', 'conclusion': None}]}))
else:
    sys.exit(f'unexpected gh call: {args}')
'''


FAKE_DATE = r'''#!/usr/bin/env python3
import os, pathlib
clock = pathlib.Path(os.environ['FAKE_STATE']) / 'clock'
print(int(clock.read_text()) if clock.exists() else 1000)
'''

FAKE_SLEEP = r'''#!/usr/bin/env python3
import os, pathlib, sys
clock = pathlib.Path(os.environ['FAKE_STATE']) / 'clock'
now = int(clock.read_text()) if clock.exists() else 1000
step = int(sys.argv[1]) if len(sys.argv) > 1 else 0
clock.write_text(str(now + step))
'''


class WaitForApkTest(unittest.TestCase):
    def run_wait(
        self,
        mode,
        timeout=5,
        poll_interval=0,
        ready_on_poll=0,
        unset_vars=(),
        extra_env=None,
    ):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, source in [
                ('gh', FAKE_GH),
                ('date', FAKE_DATE),
                ('sleep', FAKE_SLEEP),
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
                FAKE_READY_ON_POLL=str(ready_on_poll),
                GITHUB_REPOSITORY='Zangetsu101/android-pass-store',
                GITHUB_RUN_ID='12345',
                APK_ARTIFACT_NAME='e2e-debug-apk-abc',
                APK_OUTPUT_DIR=str(out_dir),
                WAIT_TIMEOUT_SECONDS=str(timeout),
                POLL_INTERVAL_SECONDS=str(poll_interval),
            )
            env.pop('BUILD_JOB_NAME', None)
            if extra_env:
                env.update(extra_env)
            for key in unset_vars:
                env.pop(key, None)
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
        self.assertEqual(result.returncode, 1)
        self.assertIn('Build job', result.stderr)
        self.assertIsNone(apk_bytes)

    def test_respects_custom_build_job_name(self):
        result, apk_bytes = self.run_wait(
            'custom-build-failed',
            extra_env={'BUILD_JOB_NAME': 'Custom APK build'},
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("Build job 'Custom APK build' failed", result.stderr)
        self.assertIsNone(apk_bytes)

    def test_retries_when_artifact_zip_is_not_finalized_yet(self):
        result, apk_bytes = self.run_wait('zip-404-then-ok')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(apk_bytes, b'fake-apk-bytes')

    def test_retries_when_artifact_zip_is_corrupt(self):
        result, apk_bytes = self.run_wait('zip-corrupt-then-ok')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(apk_bytes, b'fake-apk-bytes')

    def test_times_out_when_only_expired_artifact_exists(self):
        result, apk_bytes = self.run_wait('expired-only', timeout=0)
        self.assertEqual(result.returncode, 1)
        self.assertIn('Timed out', result.stderr)
        self.assertIsNone(apk_bytes)

    def test_keeps_polling_when_build_job_succeeds_before_artifact_is_listed(self):
        result, apk_bytes = self.run_wait('build-succeeded-before-artifact')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(apk_bytes, b'fake-apk-bytes')

    def test_times_out_when_artifact_zip_lacks_apk(self):
        result, apk_bytes = self.run_wait('zip-missing-apk', timeout=0)
        self.assertEqual(result.returncode, 1)
        self.assertIn('Timed out', result.stderr)
        self.assertIsNone(apk_bytes)

    def test_ignores_unrelated_artifacts_failed_other_jobs_and_empty_jobs(self):
        result, apk_bytes = self.run_wait('unrelated-noise')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(apk_bytes, b'fake-apk-bytes')

    def test_fails_when_required_env_var_is_missing(self):
        for var in ('GITHUB_REPOSITORY', 'GITHUB_RUN_ID', 'APK_ARTIFACT_NAME'):
            with self.subTest(var=var):
                result, apk_bytes = self.run_wait('ready-on-second-poll', unset_vars=(var,))
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(var, result.stderr)
                self.assertIsNone(apk_bytes)

    def test_timeout_respects_configured_limits_across_boundaries(self):
        for limit in (2, 4):
            with self.subTest(limit=limit, case='below'):
                result, apk_bytes = self.run_wait(
                    'never',
                    timeout=limit,
                    poll_interval=1,
                    ready_on_poll=limit,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(apk_bytes, b'fake-apk-bytes')

            with self.subTest(limit=limit, case='at'):
                result, apk_bytes = self.run_wait(
                    'never',
                    timeout=limit,
                    poll_interval=1,
                    ready_on_poll=limit + 1,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(apk_bytes, b'fake-apk-bytes')

            with self.subTest(limit=limit, case='above'):
                result, apk_bytes = self.run_wait(
                    'never',
                    timeout=limit,
                    poll_interval=1,
                    ready_on_poll=limit + 2,
                )
                self.assertEqual(result.returncode, 1)
                self.assertIn(f'Timed out after {limit}s', result.stderr)
                self.assertIsNone(apk_bytes)


if __name__ == '__main__':
    unittest.main()
