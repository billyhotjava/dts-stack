import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[1]

class DbtRuntimeStartupTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.project = self.root / 'project'
        self.profiles = self.root / 'profiles'
        self.bin = self.root / 'bin'
        self.bin.mkdir()
        self.lease = '20000000-0000-4000-8000-000000000002'
        self.group = '10000000-0000-4000-8000-000000000001'
        import hashlib
        config = 'name: fixture\nvars:\n  dts_structure_build:\n    purpose: STRUCTURE_BUILD\n    schemaVersion: 1\n    mode: CREATE_ONLY\n'
        self.checksum = hashlib.sha256(b'dbt_project.yml\0' + config.encode() + b'\0').hexdigest()
        candidate = self.project / '.dts-scoped-runs' / ('candidate-' + self.checksum)
        candidate.mkdir(parents=True)
        (candidate / 'dbt_project.yml').write_text(config)
        (self.profiles / self.lease).mkdir(parents=True)
        (self.profiles / self.lease / 'profiles.yml').write_text('{}\n')
        text = (REPO / 'services/dts-dbt/run-model-build.sh').read_text()
        for old, new in [('/opt/dbt', str(self.project)), ('/run/dts-dbt-runtime', str(self.profiles)),
                         ('/run/dts-dbt-model-runs', str(self.root/'state')),
                         ('/usr/local/bin/verify-dbt-runtime', str(self.bin/'verify'))]:
            text = text.replace(old, new)
        self.wrapper = self.root / 'wrapper.sh'
        self.wrapper.write_text(text)
        self.executable('verify', '#!/bin/sh\nexit 0\n')
        self.executable('awk', '#!/bin/sh\nfor arg in "$@"; do case "$arg" in path=*/profiles) echo ro; exit 0 ;; esac; done\necho rw\n')
        self.executable('dbt', '''#!/bin/sh
printf started > "$RUNTIME_TEST_ROOT/dbt-started"
while [ "$#" -gt 0 ]; do
 if [ "$1" = --target-path ]; then output=$2; fi
 shift
done
if [ "${TEST_ARTIFACTS:-yes}" = yes ]; then
 mkdir -p "$output"
 printf '{}' > "$output/manifest.json"
 printf '{}' > "$output/run_results.json"
fi
exit "${TEST_DBT_EXIT:-0}"
''')

    def executable(self, name, text):
        path = self.bin / name
        path.write_text(text)
        path.chmod(0o755)

    def run_wrapper(self, **extra):
        env = dict(os.environ, PATH=str(self.bin)+':'+os.environ['PATH'], RUNTIME_TEST_ROOT=str(self.root))
        env.update(extra)
        return subprocess.run(['sh', str(self.wrapper), 'run-empty', self.lease, self.checksum,
                               'dev', 'model_a', str(self.profiles), self.group, '3600', '4'],
                              env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True)

    def test_verifier_missing_is_distinct_from_execution_denied(self):
        (self.bin/'verify').unlink()
        result = self.run_wrapper()
        self.assertEqual(result.returncode, 64)
        self.assertIn('DBT_RUNTIME_VERIFIER_UNAVAILABLE', result.stderr)
        self.executable('verify', '#!/bin/sh\nexit 0\n')
        (self.bin/'verify').chmod(0o644)
        result = self.run_wrapper()
        self.assertEqual(result.returncode, 126)
        self.assertIn('DBT_RUNTIME_VERIFIER_FAILED', result.stderr)
        self.assertNotIn('DBT_RUNTIME_VERIFIER_UNAVAILABLE', result.stderr)
        self.assertFalse((self.root/'dbt-started').exists())

    def test_unstructured_verifier_crash_keeps_exit_and_runtime_failure(self):
        self.executable('verify', '#!/bin/sh\necho crash >&2\nexit 1\n')
        result = self.run_wrapper()
        self.assertEqual(result.returncode, 1)
        self.assertIn('DBT_RUNTIME_VERIFIER_FAILED', result.stderr)
        self.assertFalse((self.root/'dbt-started').exists())

    def test_structured_verifier_failure_is_preserved(self):
        self.executable('verify', '#!/bin/sh\necho \'{"status":"FAILED","code":"DBT_RUNTIME_ENV_METADATA_MISMATCH"}\' >&2\nexit 21\n')
        result = self.run_wrapper()
        self.assertEqual(result.returncode, 21)
        self.assertIn('DBT_RUNTIME_ENV_METADATA_MISMATCH', result.stderr)
        self.assertNotIn('"code":"DBT_RUNTIME_VERIFIER_FAILED"', result.stderr)

    def test_thread_failure_is_not_reported_as_a_missing_verifier_or_as_proven_seccomp(self):
        import sys, shlex
        self.executable('python3', f'''#!/bin/sh
if [ "$#" -gt 1 ]; then exec {shlex.quote(sys.executable)} "$@"; fi
echo '{{"status":"FAILED","code":"DBT_RUNTIME_THREAD_START_FAILED","errno":null}}'
exit 64
''')
        result = self.run_wrapper()
        self.assertEqual(result.returncode, 64)
        self.assertIn('DBT_RUNTIME_THREAD_START_FAILED', result.stderr)
        self.assertNotIn('DBT_RUNTIME_SECCOMP_RESTRICTED', result.stderr)
        self.assertFalse((self.root/'dbt-started').exists())

    def test_failed_parse_without_artifacts_has_a_process_error_not_an_artifact_sync_error(self):
        result = self.run_wrapper(TEST_DBT_EXIT='2', TEST_ARTIFACTS='no')
        self.assertEqual(result.returncode, 2)
        failure = json.loads(result.stderr.strip().splitlines()[-1])
        self.assertEqual(failure['code'], 'DBT_PROCESS_NO_ARTIFACTS')
        self.assertEqual(failure['exitCode'], 2)

    def test_model_failure_with_artifacts_remains_available_for_per_model_sync(self):
        result = self.run_wrapper(TEST_DBT_EXIT='1')
        self.assertEqual(result.returncode, 1)
        self.assertNotIn('DBT_PROCESS_NO_ARTIFACTS', result.stderr)
        self.assertTrue((self.project/'.dts-run-artifacts'/self.group/'target/run_results.json').exists())

    def test_success_still_runs_dbt_and_writes_only_its_group_output(self):
        result = self.run_wrapper()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.root/'dbt-started').exists())
        self.assertTrue((self.project/'.dts-run-artifacts'/self.group/'target/manifest.json').exists())

if __name__ == '__main__':
    unittest.main()
