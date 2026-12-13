"""Exercise scenario selection, sharding, and driver reuse in run.sh without a device."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]

FAKE_PREPARE = r'''#!/usr/bin/env bash
set -euo pipefail
mkdir -p build/e2e
if [[ "${FAKE_ENROLLED:-0}" == "1" ]]; then
  touch build/e2e/.driver-installed
fi
'''

FAKE_HELPER = r'''#!/usr/bin/env bash
exit 0
'''

FAKE_MAESTRO = r'''#!/usr/bin/env python3
import json, os, pathlib, sys
pathlib.Path(os.environ['FAKE_OUT']).write_text(json.dumps(sys.argv[1:]))
'''


class RunScriptTest(unittest.TestCase):
    def run_script(self, args, enrolled=False, scenarios=None):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workspace = root / 'workspace'
            scripts = workspace / 'e2e/scripts'
            scenarios_dir = workspace / 'e2e/scenarios'
            scripts.mkdir(parents=True)
            scenarios_dir.mkdir(parents=True)

            shutil.copy2(ROOT / 'e2e/scripts/run.sh', scripts / 'run.sh')
            (scripts / 'prepare-device.sh').write_text(FAKE_PREPARE)
            (scripts / 'accept-biometric-prompts.sh').write_text(FAKE_HELPER)

            if scenarios is None:
                for path in sorted((ROOT / 'e2e/scenarios').glob('*.yaml')):
                    shutil.copy2(path, scenarios_dir / path.name)
            else:
                for name, size in scenarios.items():
                    (scenarios_dir / f'{name}.yaml').write_text('x' * size)

            maestro = root / 'maestro'
            maestro.write_text(FAKE_MAESTRO)
            maestro.chmod(0o755)
            out_file = root / 'maestro-args.json'
            env = dict(
                os.environ,
                MAESTRO_BIN=str(maestro),
                ANDROID_SERIAL='emulator-test',
                FAKE_OUT=str(out_file),
                FAKE_ENROLLED='1' if enrolled else '0',
            )
            result = subprocess.run(
                ['bash', str(scripts / 'run.sh'), *args],
                env=env,
                capture_output=True,
                text=True,
            )
            maestro_args = None
            if out_file.exists():
                import json
                maestro_args = json.loads(out_file.read_text())
            return result, maestro_args

    def test_all_runs_scenarios_directory(self):
        result, args = self.run_script(['all'])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(args[-1], 'e2e/scenarios')
        self.assertNotIn('--no-reinstall-driver', args)

    def test_single_scenario_runs_its_file(self):
        result, args = self.run_script(['otp'])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(args[-1], 'e2e/scenarios/otp.yaml')

    def test_unknown_scenario_fails(self):
        result, args = self.run_script(['does_not_exist'])
        self.assertNotEqual(result.returncode, 0)
        self.assertIsNone(args)
        self.assertIn('Unknown scenario', result.stderr)

    def test_driver_reinstall_is_skipped_when_prepare_device_installed_it(self):
        result, args = self.run_script(['onboarding'], enrolled=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('--no-reinstall-driver', args)

    def test_shards_partition_all_scenarios_disjointly(self):
        expected = {f'e2e/scenarios/{p.name}' for p in (ROOT / 'e2e/scenarios').glob('*.yaml')}
        seen = []
        counts = []
        for idx in range(1, 6):
            result, args = self.run_script(['--shard', f'{idx}/5'])
            self.assertEqual(result.returncode, 0, result.stderr)
            flows = [a for a in args if a.startswith('e2e/scenarios/')]
            self.assertTrue(flows, f'Shard {idx}/5 was empty')
            seen.extend(flows)
            counts.append(len(flows))
        self.assertEqual(len(seen), len(set(seen)), 'Duplicate scenarios across shards')
        self.assertEqual(set(seen), expected, 'Shards did not cover all scenarios')
        self.assertLessEqual(max(counts) - min(counts), 1, f'Unbalanced shard counts: {counts}')

    def test_empty_shard_exits_cleanly_without_invoking_maestro(self):
        result, args = self.run_script(['--shard', '3/3'], scenarios={'a': 10, 'b': 20})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIsNone(args)

    def test_invalid_shard_specs_fail(self):
        for bad in ('0/5', '6/5', '1/0', 'abc', ''):
            result, args = self.run_script(['--shard', bad])
            self.assertNotEqual(result.returncode, 0, f'Expected failure for shard {bad!r}')
            self.assertIsNone(args)


if __name__ == '__main__':
    unittest.main()
