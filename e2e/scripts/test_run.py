import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]

FAKE_ADB = r'''#!/usr/bin/env python3
import os, pathlib, sys
args = sys.argv[1:]
root = pathlib.Path(os.environ['FAKE_DEVICE'])
if args == ['shell', 'am', 'get-current-user']:
    print(0)
elif args == ['shell', 'dumpsys', 'fingerprint']:
    enrolled = os.environ['FAKE_DEVICE_STATE'] == 'enrolled' or (root / 'enrolled').exists()
    print('{"prints":[{"id":0,"count":%d}]}' % int(enrolled))
elif args == ['shell', 'dumpsys', 'window']:
    print('mCurrentFocus=Window{app}')
elif args == ['shell', 'dumpsys', 'window', 'policy']:
    print('    KeyguardServiceDelegate\n      showing=false')
elif args[:3] == ['shell', 'getprop', 'ro.kernel.qemu']:
    print(1)
elif args[:3] == ['shell', 'locksettings', 'verify']:
    sys.exit(0 if '--old' not in args else 1)
'''

FAKE_MAESTRO = r'''#!/usr/bin/env python3
import json, os, pathlib, sys
root = pathlib.Path(os.environ['FAKE_DEVICE'])
with (root / 'maestro-calls.jsonl').open('a') as log:
    log.write(json.dumps(sys.argv[1:]) + '\n')
if sys.argv[-1].endswith('enroll_fingerprint.yaml'):
    (root / 'enrolled').touch()
'''


class RunScriptTest(unittest.TestCase):
    def run_script(self, args, device_state='enrolled', scenarios=None, extra_env=None):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workspace = root / 'workspace'
            scripts = workspace / 'e2e/scripts'
            scenarios_dir = workspace / 'e2e/scenarios'
            scripts.mkdir(parents=True)
            scenarios_dir.mkdir(parents=True)

            for name in ('run.sh', 'prepare-device.sh', 'accept-biometric-prompts.sh'):
                shutil.copy2(ROOT / 'e2e/scripts' / name, scripts / name)

            if scenarios is None:
                for path in sorted((ROOT / 'e2e/scenarios').glob('*.yaml')):
                    shutil.copy2(path, scenarios_dir / path.name)
            else:
                for name, size in scenarios.items():
                    (scenarios_dir / f'{name}.yaml').write_text('x' * size)

            for name, source in [
                ('adb', FAKE_ADB),
                ('maestro', FAKE_MAESTRO),
                ('sleep', '#!/bin/sh\nexit 0\n'),
            ]:
                path = root / name
                path.write_text(source)
                path.chmod(0o755)

            env = dict(
                os.environ,
                PATH=f'{root}:{os.environ["PATH"]}',
                MAESTRO_BIN=str(root / 'maestro'),
                ANDROID_SERIAL='emulator-test',
                FAKE_DEVICE=directory,
                FAKE_DEVICE_STATE=device_state,
            )
            env.pop('MAESTRO_NO_REINSTALL_DRIVER', None)
            if extra_env:
                env.update(extra_env)
            result = subprocess.run(
                ['bash', str(scripts / 'run.sh'), *args],
                env=env,
                capture_output=True,
                text=True,
            )
            calls_file = root / 'maestro-calls.jsonl'
            calls = [json.loads(line) for line in calls_file.read_text().splitlines()] if calls_file.exists() else []
            return result, calls

    def test_all_runs_scenarios_directory(self):
        result, calls = self.run_script(['all'], device_state='enrolled')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(calls), 1)
        self.assertEqual(calls[0][-1], 'e2e/scenarios')
        self.assertNotIn('--no-reinstall-driver', calls[0])

    def test_single_scenario_runs_its_file(self):
        result, calls = self.run_script(['otp'], device_state='enrolled')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(calls), 1)
        self.assertEqual(calls[0][-1], 'e2e/scenarios/otp.yaml')

    def test_no_reinstall_driver_env_var_skips_reinstall(self):
        result, calls = self.run_script(
            ['otp'],
            device_state='enrolled',
            extra_env={'MAESTRO_NO_REINSTALL_DRIVER': '1'},
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(calls), 1)
        self.assertIn('--no-reinstall-driver', calls[0])

    def test_no_reinstall_driver_env_var_zero_still_allows_reinstall(self):
        result, calls = self.run_script(
            ['otp'],
            device_state='enrolled',
            extra_env={'MAESTRO_NO_REINSTALL_DRIVER': '0'},
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(calls), 1)
        self.assertNotIn('--no-reinstall-driver', calls[0])

    def test_unknown_scenario_fails(self):
        result, calls = self.run_script(['does_not_exist'])
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(calls, [])
        self.assertIn('Unknown scenario', result.stderr)

    def test_driver_reinstall_is_skipped_when_prepare_device_enrolled_fingerprint(self):
        result, calls = self.run_script(['onboarding'], device_state='fresh')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(calls), 4)
        self.assertNotIn('--no-reinstall-driver', calls[0])
        self.assertIn('--no-reinstall-driver', calls[1])
        self.assertIn('--no-reinstall-driver', calls[2])
        self.assertIn('--no-reinstall-driver', calls[3])
        self.assertEqual(calls[3][-1], 'e2e/scenarios/onboarding.yaml')

    def test_shards_partition_all_scenarios_disjointly(self):
        expected = {f'e2e/scenarios/{p.name}' for p in (ROOT / 'e2e/scenarios').glob('*.yaml')}
        seen = []
        for idx in range(1, 6):
            result, calls = self.run_script(['--shard', f'{idx}/5'])
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(len(calls), 1)
            flows = [a for a in calls[0] if a.startswith('e2e/scenarios/')]
            self.assertTrue(flows, f'Shard {idx}/5 was empty')
            seen.extend(flows)
        self.assertEqual(len(seen), len(set(seen)), 'Duplicate scenarios across shards')
        self.assertEqual(set(seen), expected, 'Shards did not cover all scenarios')

    def test_shards_snake_draft_heaviest_with_lightest(self):
        scenarios = {'xl': 400, 'lg': 300, 'md': 200, 'sm': 100}
        result1, calls1 = self.run_script(['--shard', '1/2'], scenarios=scenarios)
        result2, calls2 = self.run_script(['--shard', '2/2'], scenarios=scenarios)
        self.assertEqual(result1.returncode, 0, result1.stderr)
        self.assertEqual(result2.returncode, 0, result2.stderr)
        shard1 = [a for a in calls1[0] if a.startswith('e2e/scenarios/')]
        shard2 = [a for a in calls2[0] if a.startswith('e2e/scenarios/')]
        self.assertEqual(shard1, ['e2e/scenarios/xl.yaml', 'e2e/scenarios/sm.yaml'])
        self.assertEqual(shard2, ['e2e/scenarios/lg.yaml', 'e2e/scenarios/md.yaml'])

    def test_empty_shard_exits_cleanly_without_invoking_maestro(self):
        result, calls = self.run_script(['--shard', '3/3'], scenarios={'a': 10, 'b': 20})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls, [])

    def test_invalid_shard_specs_fail(self):
        for bad in ('0/5', '6/5', '1/0', 'abc', ''):
            result, calls = self.run_script(['--shard', bad])
            self.assertNotEqual(result.returncode, 0, f'Expected failure for shard {bad!r}')
            self.assertEqual(calls, [])


if __name__ == '__main__':
    unittest.main()
