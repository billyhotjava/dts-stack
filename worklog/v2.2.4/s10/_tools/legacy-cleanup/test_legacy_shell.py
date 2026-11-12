import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT=Path(__file__).with_name('drop-legacy-tables.sh')
FAKE_DOCKER="""#!/usr/bin/env bash
set -euo pipefail
printf '%s\\n' "$*" >> "$DOCKER_TRACE"
case "$1" in
 inspect) echo true;;
 exec)
  sql=$(cat)
  case "$sql" in
   *pg_database*) echo 1;;
   *to_regclass*) echo t;;
   *string_agg*)
    if [[ "$FAIL_GUARD" == platform ]]; then echo 'fixture platform query error' >&2; exit 23; fi
    echo 'ods_budget_v2|ARCHIVED|f';;
   *query_to_xml*) echo 'fixture warehouse query error' >&2; exit 24;;
   *) echo 'unexpected fake SQL' >&2; exit 79;;
  esac;;
 *) echo 'unexpected fake Docker command' >&2; exit 78;;
esac
"""

class LegacyShellFailureTest(unittest.TestCase):
    def run_failure(self,guard,message):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            (root/'docker').write_text(FAKE_DOCKER);(root/'docker').chmod(0o755)
            targets=root/'tables.txt';targets.write_text('biadmin.public.ods_budget_v2\n')
            trace=root/'trace'
            env=dict(os.environ,PATH=directory+':'+os.environ['PATH'],PG_CONTAINER='isolated-fake',
                     PLATFORM_DB='dts_platform',BACKUP_DIR=directory,DOCKER_TRACE=str(trace),FAIL_GUARD=guard)
            r=subprocess.run(['bash',str(SCRIPT),'apply','-y','-f',str(targets)],
                             env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE,universal_newlines=True)
            self.assertNotEqual(r.returncode,0)
            self.assertIn(message,r.stdout+r.stderr)
            self.assertNotIn('pg_dump',trace.read_text())
            for log in root.glob('*.log'):self.assertEqual(log.stat().st_mode & 0o777,0o600)

    def test_platform_query_failure_cannot_bypass_ownership_guard(self):
        self.run_failure('platform','平台归属查询失败')

    def test_warehouse_query_failure_is_not_treated_as_absent_tables(self):
        self.run_failure('warehouse','数仓表状态查询失败')

if __name__=='__main__':unittest.main()
