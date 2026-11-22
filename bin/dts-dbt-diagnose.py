#!/usr/bin/env python3
"""Collect bounded, allowlisted dbt/Airflow diagnostics. Python >= 3.7, Docker only.

No build/restart/install/config writes. Only the requested host report is created.
SQL is SELECT in a READ ONLY transaction. Raw logs, env, SQL, profiles and XCom
are never printed. Container probes disable Python bytecode generation.

Includes Claude dbt-precheck.sh checks without its temporary file writes.
Usage (host root):
  python3 dts-dbt-diagnose.py --job-id 835
  python3 dts-dbt-diagnose.py --latest-project
  python3 dts-dbt-diagnose.py --bundle-checksum <64 hex> --build-action run-empty
The latest-project option is uncorrelated context, never proof of a failed run.
"""
import argparse
from collections import Counter
from datetime import datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys

VERSION = "4"
RUNTIME_FILES = (
    "services/dts-dbt/run-model-build.sh",
    "services/dts-airflow/extra/dts_runtime/dbt_task_factory.py",
    "services/dts-dbt/macros/dts_platform/get_custom_schema.sql",
    "services/dts-dbt/macros/dts_platform/dts_schema_only.sql",
    "services/dts-dbt/macros/dts_platform/dts_structure_create.sql",
    "services/dts-dbt/macros/dts_platform/dts_empty_ref.sql",
    "services/dts-dbt/macros/dts_platform/ensure_date_helpers.sql",
    "services/dts-dbt/macros/dts_platform/parse_date_safe.sql",
    "services/dts-dbt/macros/dts_platform/parse_numeric_safe.sql",
    "services/dts-dbt/macros/dts_platform/nullif_placeholder.sql",
    "services/dts-dbt/macros/dts_platform/truncate_relation.sql",
    "services/dts-dbt/macros/dts_platform/dts_unique_combination.sql",
)
CHECKSUM = re.compile(r"^[0-9a-f]{64}$")
IMAGE_ID = re.compile(r"^sha256:[0-9a-f]{64}$")
# Free text is never relayed: extract only fixed categories and error codes.
MARKER_RULES = (
    ("thread_creation_failed", re.compile(r"can't start new thread|cannot start new thread", re.I)),
    ("permission_denied", re.compile(r"permission denied|operation not permitted", re.I)),
    ("oci_exec_failed", re.compile(r"OCI runtime exec failed", re.I)),
    ("compilation_error", re.compile(r"Compilation Error|Parsing Error", re.I)),
    ("database_error", re.compile(r"Database Error", re.I)),
    ("connection_failed", re.compile(r"connection refused|could not connect|connection timed out", re.I)),
    ("out_of_memory", re.compile(r"out of memory|MemoryError|oom-kill", re.I)),
    ("dbt_started", re.compile(r"Running with dbt=")),
    ("artifact_invalid", re.compile(r"MODEL_DBT_ARTIFACT_INVALID")),
)


def log_markers(text):
    found = []
    for number, line in enumerate(text.splitlines(), 1):
        line = re.sub(r'\x1b\[[0-9;?]*[ -/]*[@-~]', '', line)
        item = {"line_in_collected_tail": number}
        codes = re.findall(r"\b(?:DBT_|MODEL_|MATERIALIZATION_)[A-Z0-9_]{2,80}\b", line) if re.search(r"FAILED|Error|ERROR|Exception|exited with code", line) else []
        if codes:
            item["codes"] = sorted(set(codes))
        exit_code = re.search(r"dbt build process exited with code (-?\d+)", line)
        if exit_code:
            item["dbt_exit_code"] = int(exit_code.group(1))
        categories = [name for name, rule in MARKER_RULES if rule.search(line)]
        if categories:
            item["categories"] = categories
        counts = re.search(r"PASS=(\d+)\s+WARN=(\d+)\s+ERROR=(\d+)\s+SKIP=(\d+)\s+TOTAL=(\d+)", line)
        if counts:
            item["counts"] = dict(zip(("pass", "warn", "error", "skip", "total"), map(int, counts.groups())))
        if len(item) > 1:
            stamp = re.search(r"\b\d{4}-\d\d-\d\d[T ]\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)?", line)
            if stamp:
                item["time"] = stamp.group(0)
            found.append(item)
    return found[-80:]


# This code runs in the managed dbt container, not in a new container.
DBT_PROBE = r'''
import hashlib, importlib.metadata, json, os, platform, resource, shutil, stat, subprocess, threading
from pathlib import Path
out = {'architecture': platform.machine(), 'uid': os.getuid(), 'gid': os.getgid()}
files = ['/usr', '/usr/local', '/usr/local/bin', '/usr/local/bin/verify-dbt-runtime', '/opt/dts-runtime/requirements.lock',
         '/opt/dts-runtime/runtime-metadata', '/opt/dbt/run-model-build.sh']
files += ['/opt/dbt/macros/' + x for x in json.loads(os.environ['DIAG_MACROS'])]
items = {}
for name in files:
    p = Path(name)
    try:
        s = p.lstat()
        item = {'mode': oct(stat.S_IMODE(s.st_mode)), 'uid': s.st_uid, 'gid': s.st_gid,
                'bytes': s.st_size, 'symlink': p.is_symlink()}
        if stat.S_ISREG(s.st_mode) and s.st_size <= 1024 * 1024:
            data = p.read_bytes()
            item['sha256'] = hashlib.sha256(data).hexdigest()
            if name.endswith('run-model-build.sh'):
                item['supports_run_empty'] = b'run-empty)' in data
                item['uses_test_x'] = b'[ -x "$RUNTIME_VERIFIER" ]' in data
        items[name] = item
    except OSError as e:
        items[name] = {'error_type': type(e).__name__, 'errno': e.errno}
out['files'] = items
out['flock_available'] = shutil.which('flock') is not None
out['mounts'] = []
for line in Path('/proc/mounts').read_text().splitlines():
    parts = line.split()
    if parts[1] in ('/', '/opt/dbt', '/run/dts-dbt-runtime', '/usr/local', '/usr/local/bin'):
        out['mounts'].append({'path': parts[1], 'flags': [x for x in parts[3].split(',') if x in ('ro', 'rw', 'noexec', 'nosuid', 'nodev')]})
out['process_security'] = {}
for line in Path('/proc/self/status').read_text().splitlines():
    key, _, value = line.partition(':')
    if key in ('Seccomp', 'NoNewPrivs', 'Threads', 'CapEff', 'VmRSS'):
        out['process_security'][key] = value.strip()
out['limits'] = {name: resource.getrlimit(getattr(resource, name)) for name in ('RLIMIT_NPROC', 'RLIMIT_NOFILE', 'RLIMIT_AS', 'RLIMIT_STACK')}
# Resolve cgroup mount roots: Docker 18.09 bind-mounts the container's own
# cgroup at /sys/fs/cgroup/<controller>, so appending /docker/<id> is wrong.
mounts = []
for line in Path('/proc/self/mountinfo').read_text().splitlines():
    before, after = line.split(' - ', 1)
    a, b = before.split(), after.split()
    if b[0] in ('cgroup', 'cgroup2'):
        mounts.append((b[0], a[3], a[4], b[2].split(',')))
cgroups = {}
for line in Path('/proc/self/cgroup').read_text().splitlines():
    _, controllers, relative = line.split(':', 2)
    if '..' in Path(relative).parts:
        continue
    for fs, mount_root, mount_point, options in mounts:
        selected = set(controllers.split(',')) & set(options)
        if fs == 'cgroup2' and not controllers:
            names = ('pids.current', 'pids.max', 'pids.events', 'memory.current', 'memory.max', 'memory.events')
        elif fs == 'cgroup' and 'pids' in selected:
            names = ('pids.current', 'pids.max', 'pids.events')
        elif fs == 'cgroup' and 'memory' in selected:
            names = ('memory.usage_in_bytes', 'memory.limit_in_bytes', 'memory.failcnt', 'memory.oom_control')
        else:
            continue
        try:
            suffix = Path(relative).relative_to(mount_root)
        except ValueError:
            continue
        root = Path(mount_point) / suffix
        for name in names:
            p = root / name
            try:
                cgroups[str(p)] = p.read_text()[:2048].strip()
            except OSError as e:
                cgroups[str(p)] = {'error_type': type(e).__name__, 'errno': e.errno}
out['cgroups'] = cgroups
try:
    t = threading.Thread(target=lambda: None)
    t.start()
    t.join(3)
    out['thread_probe'] = {'ok': not t.is_alive()}
except (RuntimeError, OSError) as e:
    out['thread_probe'] = {'ok': False, 'error_type': type(e).__name__, 'errno': getattr(e, 'errno', None)}
out['versions'] = {}
for name in ('dbt-core', 'dbt-postgres', 'dbt-common', 'dbt-adapters'):
    try:
        out['versions'][name] = importlib.metadata.version(name)
    except importlib.metadata.PackageNotFoundError:
        out['versions'][name] = None
out['profile_root_exists'] = Path('/run/dts-dbt-runtime').is_dir()
# Directory metadata only. Never open profiles.yml or print lease contents.
runtime_root = Path('/run/dts-dbt-runtime')
out['runtime_lease_directories'] = []
if runtime_root.is_dir():
    entries = list(runtime_root.iterdir())
    out['runtime_root_entry_count'] = len(entries)
    for entry in sorted(entries, key=lambda x: x.name)[:8]:
        try:
            info = entry.lstat()
            out['runtime_lease_directories'].append({
                'managed_run_id': entry.name if re.fullmatch(r'[0-9a-f-]{36}', entry.name) else None,
                'mode': oct(stat.S_IMODE(info.st_mode)), 'uid': info.st_uid, 'gid': info.st_gid,
                'is_directory': stat.S_ISDIR(info.st_mode), 'symlink': entry.is_symlink()})
        except OSError as error:
            out['runtime_lease_directories'].append({'error_type': type(error).__name__, 'errno': error.errno})
print('DTS_DIAG_JSON=' + json.dumps(out))
'''

ARTIFACT_PROBE = r'''
import hashlib, json, os, re, stat
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
checksum = os.environ['DIAG_CHECKSUM']
p = Path('/opt/dbt/.dts-scoped-runs') / ('candidate-' + checksum)
out = {'checksum': checksum, 'exists': p.exists(), 'symlink': p.is_symlink(),
       'parent_symlink': p.parent.is_symlink()}
def metadata_file(path):
    try:
        s = path.lstat()
        item = {'bytes': s.st_size, 'mode': oct(stat.S_IMODE(s.st_mode)),
                'uid': s.st_uid, 'gid': s.st_gid, 'symlink': path.is_symlink(),
                'mtime_utc': datetime.fromtimestamp(s.st_mtime, timezone.utc).isoformat()}
        return item
    except OSError as e:
        return {'error_type': type(e).__name__, 'errno': e.errno}
if p.is_dir() and not p.is_symlink() and not p.parent.is_symlink():
    files, links, big, total = [], [], [], 0
    for root, dirs, names in os.walk(str(p), followlinks=False):
        for name in dirs + names:
            path = Path(root) / name
            if path.is_symlink():
                links.append(path.relative_to(p).as_posix())
        dirs[:] = [d for d in dirs if not (Path(root) / d).is_symlink()
                   and not (Path(root) == p and d in ('target', 'logs'))]
        for name in names:
            path = Path(root) / name
            if name == '.dts-active' or path.is_symlink():
                continue
            s = path.stat()
            if not stat.S_ISREG(s.st_mode):
                continue
            total += s.st_size
            files.append(path)
            if s.st_size > 5 * 1024 * 1024:
                big.append(s.st_size)
        if len(files) > 10000 or total > 100 * 1024 * 1024:
            break
    out.update(file_count=len(files), total_bytes=total, symlink_count=len(links),
               files_over_5m=len(big), scan_limited=len(files) > 10000 or total > 100 * 1024 * 1024)
    if not links and not big and not out['scan_limited']:
        h = hashlib.sha256()
        for path in sorted(files, key=lambda x: x.relative_to(p).as_posix().encode('utf-16-be')):
            h.update(path.relative_to(p).as_posix().encode()); h.update(b'\0')
            with path.open('rb') as f:
                for chunk in iter(lambda: f.read(65536), b''):
                    h.update(chunk)
            h.update(b'\0')
        out['actual_checksum'] = h.hexdigest()
        out['checksum_matches'] = h.hexdigest() == checksum
    config = p / 'dbt_project.yml'
    out['project_file'] = metadata_file(config)
    out['project_file_is_regular'] = config.is_file() and not config.is_symlink()
    if config.is_file() and not config.is_symlink() and config.stat().st_size <= 5 * 1024 * 1024:
        import yaml
        try:
            doc = yaml.safe_load(config.read_text())
            v = doc.get('vars') if isinstance(doc, dict) else None
            proof = v.get('dts_structure_build') if isinstance(v, dict) else None
            out['structure_build_marker_valid'] = (isinstance(proof, dict) and proof.get('purpose') == 'STRUCTURE_BUILD'
                and type(proof.get('schemaVersion')) is int and proof['schemaVersion'] == 1 and proof.get('mode') == 'CREATE_ONLY')
        except yaml.YAMLError:
            out['project_yaml_invalid'] = True
    out['artifacts'] = {}
    wrapper = Path('/opt/dbt/run-model-build.sh')
    run_layout = wrapper.is_file() and wrapper.stat().st_size <= 1024 * 1024 and b'.dts-run-artifacts' in wrapper.read_bytes()
    artifact_root = p
    if run_layout:
        group = os.environ.get('DIAG_RUN_GROUP', '')
        if not re.fullmatch(r'[0-9a-f-]{36}', group):
            out['run_identity_required'] = True
            print('DTS_DIAG_JSON=' + json.dumps(out))
            raise SystemExit(0)
        output_root = Path('/opt/dbt/.dts-run-artifacts')
        artifact_root = output_root / group
        if output_root.is_symlink() or artifact_root.is_symlink():
            out['artifact_path_invalid'] = True
            print('DTS_DIAG_JSON=' + json.dumps(out))
            raise SystemExit(0)
        out['run_output_group'] = group
    out['artifact_layout'] = 'run-group' if run_layout else 'legacy-candidate'
    for name in ('manifest.json', 'run_results.json'):
        path = artifact_root / 'target' / name
        item = metadata_file(path)
        if path.is_file() and not path.is_symlink() and not (artifact_root / 'target').is_symlink() and 2 <= path.stat().st_size <= 25 * 1024 * 1024:
            try:
                doc = json.loads(path.read_text())
                item['json_object'] = isinstance(doc, dict)
                if isinstance(doc, dict):
                    metadata = doc.get('metadata')
                    if isinstance(metadata, dict):
                        for key, pattern in (('invocation_id', r'^[0-9a-fA-F-]{36}$'), ('generated_at', r'^[0-9TZtz:.+ -]{10,64}$')):
                            value = metadata.get(key)
                            if isinstance(value, str) and re.fullmatch(pattern, value):
                                item[key] = value
                    field = 'nodes' if name == 'manifest.json' else 'results'
                    value = doc.get(field)
                    item[field + '_type_valid'] = isinstance(value, dict if field == 'nodes' else list)
                    if item[field + '_type_valid']:
                        item[field + '_count'] = len(value)
                    if field == 'results' and isinstance(value, list):
                        allowed = ('success', 'pass', 'warn', 'error', 'fail', 'skipped', 'runtime error')
                        item['statuses'] = dict(Counter(x.get('status') if x.get('status') in allowed else 'other'
                            for x in value if isinstance(x, dict)))
            except (ValueError, UnicodeError):
                item['invalid_json_or_encoding'] = True
        out['artifacts'][name] = item
    log = artifact_root / 'logs' / 'dbt.log'
    out['dbt_log'] = metadata_file(log)
    if log.is_file() and not log.is_symlink() and not (artifact_root / 'logs').is_symlink():
        with log.open('rb') as f:
            f.seek(max(0, log.stat().st_size - 1024 * 1024))
            text = f.read(1024 * 1024).decode('utf-8', 'replace')
        out['dbt_log']['markers'] = log_markers(text)
print('DTS_DIAG_JSON=' + json.dumps(out))
'''

# Claude's newest-project convenience is opt-in and cannot be mixed with a run identity.
LATEST_PROJECT_PROBE = r'''
import json, re
from pathlib import Path
root = Path('/opt/dbt/.dts-scoped-runs')
out = {'exists': root.is_dir(), 'parent_symlink': root.is_symlink()}
if out['exists'] and not out['parent_symlink']:
    candidates = []
    scanned = 0
    for entry in root.iterdir():
        scanned += 1
        if scanned > 10000:
            out['scan_limited'] = True
            break
        if re.fullmatch(r'candidate-[0-9a-f]{64}', entry.name) and entry.is_dir() and not entry.is_symlink():
            candidates.append((entry.stat().st_mtime_ns, entry.name))
    out['candidate_count'] = len(candidates)
    if candidates and not out.get('scan_limited'):
        stamp, name = max(candidates)
        out.update(checksum=name[len('candidate-'):], mtime_ns=stamp)
print('DTS_DIAG_JSON=' + json.dumps(out))
'''


AIRFLOW_PROBE = r'''
import contextlib, io, json, os, re
from datetime import datetime, timezone
from pathlib import Path
out = {}
# Airflow import diagnostics can contain connection URIs: never relay raw stdout/stderr.
try:
    with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
        from sqlalchemy import text
        from airflow.configuration import conf
        from airflow.models.dagrun import DagRun
        from airflow.models.taskinstance import TaskInstance
        from airflow.utils.log.file_task_handler import FileTaskHandler
        from airflow.utils.session import create_session
        with create_session() as session:
            session.execute(text('SET TRANSACTION READ ONLY'))
            q = session.query(TaskInstance).filter(TaskInstance.task_id == 'dbt_build')
            job = os.environ.get('DIAG_JOB')
            if job:
                q = q.filter(TaskInstance.job_id == int(job))
            else:
                q = q.filter(TaskInstance.dag_id == os.environ['DIAG_DAG'], TaskInstance.run_id == os.environ['DIAG_RUN'])
            matches = q.all()
            out['matching_tasks'] = len(matches)
            if len(matches) != 1:
                out['identity_unresolved'] = True
            else:
                selected = matches[0]
                dr = session.query(DagRun).filter(DagRun.dag_id == selected.dag_id, DagRun.run_id == selected.run_id).one()
                supplied = dr.conf if isinstance(dr.conf, dict) else {}
                run = {'job_id': selected.job_id, 'dag_id': selected.dag_id, 'run_id': selected.run_id}
                for key in ('bundleChecksum', 'pipelineRunGroupId', 'runPurpose'):
                    value = supplied.get(key)
                    rule = r'^[0-9a-f]{64}$' if key == 'bundleChecksum' else r'^[A-Za-z0-9_-]{1,64}$'
                    if isinstance(value, str) and re.fullmatch(rule, value):
                        run[key] = value
                out['run'] = run
                root = Path(conf.get('logging', 'base_log_folder')).resolve()
                handler = FileTaskHandler(str(root))
                out['tasks'] = []
                for ti in session.query(TaskInstance).filter(TaskInstance.dag_id == selected.dag_id, TaskInstance.run_id == selected.run_id).order_by(TaskInstance.task_id).all():
                    attempt = ti._try_number
                    if ti.task_id not in ('prepare_runtime', 'dbt_build', 'sync_manifest_and_probe', 'finalize_run'):
                        continue
                    item = {'task_id': ti.task_id, 'job_id': ti.job_id, 'attempt': attempt, 'state': ti.state,
                            'started_at': ti.start_date.isoformat() if ti.start_date else None,
                            'ended_at': ti.end_date.isoformat() if ti.end_date else None}
                    if attempt > 0:
                        path = root / handler._render_filename(ti, attempt)
                        if root in path.resolve().parents and path.is_file() and not path.is_symlink():
                            s = path.stat()
                            item.update(log_exists=True, log_bytes=s.st_size,
                                log_mtime_utc=datetime.fromtimestamp(s.st_mtime, timezone.utc).isoformat(), tail_limited=s.st_size > 1024 * 1024)
                            with path.open('rb') as f:
                                f.seek(max(0, s.st_size - 1024 * 1024))
                                raw = f.read(1024 * 1024).decode('utf-8', 'replace')
                            item['markers'] = log_markers(raw)
                        else:
                            item['log_unavailable'] = True
                    out['tasks'].append(item)
except Exception as e:
    # Diagnostic boundary: record a failed probe without exposing connection details.
    out = {'probe_failed': True, 'error_type': type(e).__name__}
print('DTS_DIAG_JSON=' + json.dumps(out))
'''


def sha256_file(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(65536), b''):
            digest.update(block)
    return digest.hexdigest()


def read_versions(root):
    values = {}
    for name in ('imgversion.conf', '.env'):
        path = root / name
        if not path.is_file():
            continue
        for line in path.read_text(errors='replace').splitlines():
            match = re.fullmatch(r'(IMAGE_DBT|IMAGE_AIRFLOW)\s*=\s*[\'"]?([A-Za-z0-9][A-Za-z0-9._:/@-]{0,255})[\'"]?\s*', line)
            if match:
                values[name + ':' + match.group(1)] = match.group(2)
    return values


class DiagnosticReport:
    def __init__(self, path, timeout):
        self.path = path
        self.timeout = timeout
        self.statuses = Counter()
        # Refuse existing paths/symlinks, and create the report owner-readable only.
        fd = os.open(str(path), os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        self.stream = os.fdopen(fd, 'w', encoding='utf-8')

    def emit(self, status, section, value):
        self.statuses[status] += 1
        record = {'status': status, 'section': section, 'data': value}
        self.stream.write(json.dumps(record, ensure_ascii=False, sort_keys=True) + '\n')
        self.stream.flush()
        print('[{}] {}'.format(status, section), flush=True)

    def command(self, section, command, input_text=None):
        try:
            result = subprocess.run(command, input=input_text, stdout=subprocess.PIPE,
                                    stderr=subprocess.PIPE, universal_newlines=True,
                                    encoding='utf-8', errors='replace', timeout=self.timeout)
        except subprocess.TimeoutExpired:
            self.emit('INCOMPLETE', section, {'reason': 'command_timeout', 'seconds': self.timeout,
                'note': 'docker exec超时只停止宿主机客户端；容器探测进程可能稍后自行结束。'})
            return None
        except OSError as error:
            self.emit('INCOMPLETE', section, {'reason': type(error).__name__, 'errno': error.errno})
            return None
        if result.returncode != 0:
            self.emit('INCOMPLETE', section, {'returncode': result.returncode,
                'markers': log_markers(result.stdout + '\n' + result.stderr), 'raw_output_omitted': True})
            return None
        return result.stdout

    def probe(self, section, container, code, extra_env=None):
        args = ['docker', 'exec', '-i', '-e', 'PYTHONDONTWRITEBYTECODE=1']
        for key, value in (extra_env or {}).items():
            args += ['-e', key + '=' + value]
        args += [container, 'python3', '-']
        # The helper is embedded into the remote probe without importing repo code.
        import inspect
        helper = 'import re\nMARKER_RULES = ' + repr([(n, r.pattern) for n, r in MARKER_RULES]) + '\n'
        helper += 'MARKER_RULES = tuple((n, re.compile(p, re.I)) for n, p in MARKER_RULES)\n'
        helper += inspect.getsource(log_markers) + '\n'
        raw = self.command(section, args, helper + code)
        if raw is None:
            return None
        records = [line[len('DTS_DIAG_JSON='):] for line in raw.splitlines() if line.startswith('DTS_DIAG_JSON=')]
        try:
            value = json.loads(records[-1]) if records else None
        except ValueError:
            value = None
        if not isinstance(value, dict):
            self.emit('INCOMPLETE', section, {'reason': 'probe_did_not_return_json', 'raw_output_omitted': True})
            return None
        self.emit('INCOMPLETE' if value.get('probe_failed') else 'INFO', section, value)
        return value


def inspect_container(report, name):
    raw = report.command('container:' + name, ['docker', 'inspect', name])
    if raw is None:
        return None
    data = json.loads(raw)[0]
    state, config, host = data['State'], data['Config'], data['HostConfig']
    labels = config.get('Labels') or {}
    item = {'name': name, 'id': data['Id'], 'image_ref': config['Image'], 'image_id': data['Image'],
        'running': state['Running'], 'status': state['Status'], 'exit_code': state['ExitCode'],
        'oom_killed': state.get('OOMKilled'), 'restart_count': data['RestartCount'],
        'started_at': state['StartedAt'], 'created_at': data['Created'], 'user': config.get('User'),
        'security_opt': host.get('SecurityOpt'), 'privileged': host.get('Privileged'),
        'apparmor_profile': data.get('AppArmorProfile'),
        'pids_limit': host.get('PidsLimit'), 'memory_limit': host.get('Memory'),
        'ulimits': host.get('Ulimits'), 'health': (state.get('Health') or {}).get('Status'),
        'compose_project': labels.get('com.docker.compose.project'),
        'compose_service': labels.get('com.docker.compose.service'),
        'compose_files': labels.get('com.docker.compose.project.config_files'),
        'mounts': [{k: x.get(k) for k in ('Type', 'Source', 'Destination', 'RW')} for x in data.get('Mounts', [])]}
    report.emit('INFO' if state['Running'] else 'WARN', 'container:' + name, item)
    return data


def image_details(report, reference):
    raw = report.command('image', ['docker', 'image', 'inspect', reference])
    if raw is None:
        return None
    value = json.loads(raw)[0]
    item = {k: value.get(k) for k in ('Id', 'RepoTags', 'RepoDigests', 'Os', 'Architecture', 'Created')}
    labels = (value.get('Config') or {}).get('Labels') or {}
    item['runtime_labels'] = {k: v for k, v in labels.items() if k.startswith('com.yuzhi.dts.dbt.runtime.')}
    report.emit('INFO', 'image:' + reference, item)
    return value


def runtime_hashes(report, root, reference):
    actual, expected = {}, {}
    for name in RUNTIME_FILES:
        for base, output in ((root, actual), (reference, expected)):
            if base is None:
                continue
            path = base / name
            try:
                s = path.lstat()
                item = {'mode': oct(stat.S_IMODE(s.st_mode)), 'bytes': s.st_size, 'symlink': path.is_symlink()}
                if stat.S_ISREG(s.st_mode) and s.st_size <= 2 * 1024 * 1024:
                    item['sha256'] = sha256_file(path)
                output[name] = item
            except OSError as error:
                output[name] = {'error_type': type(error).__name__, 'errno': error.errno}
    report.emit('INFO', 'host_runtime_files', actual)
    if reference is not None:
        comparable = [name for name in RUNTIME_FILES if expected[name].get('sha256')]
        unverified = [name for name in RUNTIME_FILES if name not in comparable]
        mismatches = [name for name in comparable if actual[name].get('sha256') != expected[name]['sha256']]
        status = 'FAIL' if mismatches else 'INCOMPLETE' if not comparable else 'WARN' if unverified else 'PASS'
        report.emit(status, 'reference_runtime_files',
                    {'reference_root': str(reference), 'expected': expected, 'mismatches': mismatches,
                     'reference_unavailable': unverified,
                     'note': '仅对有参考SHA的文件判定一致性；参考包未包含或不可读的项单列，不算通过，也不误报为目标文件变更。平台可在启动时生成部分公共宏，需结合正式生成逻辑核对。'})
    else:
        report.emit('SKIP', 'reference_runtime_files', {'reason': '未指定--reference-root，不能确认交付一致性。'})
    return actual


def collect_kysec_status(report):
    if shutil.which('getstatus') is None:
        report.emit('SKIP', 'kysec', {'reason': 'getstatus_not_found', 'note': '命令不存在不等于KySec已关闭。'})
        return
    raw = report.command('kysec', ['getstatus'])
    if raw is None:
        return
    match = re.search(r'^\s*KySec\s+status\s*:\s*(Disabled|Enabled|Enforcing|Permissive)\s*$', raw, re.I | re.M)
    if match:
        report.emit('INFO', 'kysec', {'status': match.group(1).lower(),
            'note': '仅记录状态；开启不等于本次故障由KySec导致，还需对应拒绝记录。'})
    else:
        report.emit('INCOMPLETE', 'kysec', {'reason': 'unrecognized_status', 'raw_output_omitted': True})


def read_deployment_mode(root):
    values = {}
    path = root / '.env'
    if path.is_file():
        for line in path.read_text(errors='replace').splitlines():
            match = re.fullmatch(r"(LEGACY_STACK|DEPLOY_MODE)\s*=\s*['\"]?(true|false|app|legacy|dev)['\"]?\s*", line)
            if match:
                values[match.group(1)] = match.group(2)
    return values


def claude_runtime_prechecks(report, probe, action):
    """Render Claude's runtime preflight checks using existing read-only observations."""
    wrapper = probe['files'].get('/opt/dbt/run-model-build.sh', {})
    supported = wrapper.get('supports_run_empty')
    report.emit('PASS' if supported else 'FAIL' if action == 'run-empty' else 'WARN',
        'precheck_run_empty_support', {'supported': supported, 'build_action': action,
            'possible_error_code': 'DBT_MANAGED_ACTION_INVALID',
            'note': 'run-empty需要新版入口；普通build不以结构构建入口是否存在判定失败。'})
    report.emit('PASS' if probe['flock_available'] else 'FAIL', 'precheck_flock',
        {'available': probe['flock_available'], 'possible_error_code': 'DBT_MANAGED_LOCK_UNAVAILABLE'})
    mounts = {item['path']: item['flags'] for item in probe['mounts']}
    for path, flag in (('/opt/dbt', 'rw'), ('/run/dts-dbt-runtime', 'ro')):
        report.emit('PASS' if flag in mounts.get(path, []) else 'FAIL', 'precheck_container_mount:' + path,
            {'flags': mounts.get(path), 'required_flag': flag,
             'possible_error_code': 'DBT_MANAGED_MOUNT_INVALID'})
    report.emit('INFO', 'precheck_runtime_directory', {
        'exists': probe['profile_root_exists'], 'entry_count': probe.get('runtime_root_entry_count'),
        'entries': probe['runtime_lease_directories'],
        'note': '仅目录元数据，不读取连接配置。运行结束后租约会清理，目录为空本身不表示故障。'})


def claude_project_prechecks(report, artifacts, action):
    """Map scoped-project checks to wrapper error codes without executing the wrapper."""
    usable = artifacts['exists'] and not artifacts['symlink'] and not artifacts['parent_symlink']
    report.emit('PASS' if usable else 'FAIL', 'precheck_project_directory', {
        'usable': usable, 'possible_error_code': 'DBT_MANAGED_PROJECT_UNAVAILABLE'})
    if not usable:
        return
    report.emit('PASS' if artifacts['project_file_is_regular'] else 'FAIL', 'precheck_project_file', {
        'regular_file': artifacts['project_file_is_regular'], 'possible_error_code': 'DBT_MANAGED_PROJECT_INVALID'})
    for field, code in (('symlink_count', 'MATERIALIZATION_BUNDLE_CONFLICT'),
                        ('files_over_5m', 'MATERIALIZATION_ARTIFACT_TOO_LARGE')):
        report.emit('FAIL' if artifacts[field] else 'INCOMPLETE' if artifacts['scan_limited'] else 'PASS',
            'precheck_project_' + field, {'count': artifacts[field], 'possible_error_code': code})
    oversized = artifacts['total_bytes'] > 100 * 1024 * 1024
    report.emit('FAIL' if oversized else 'INCOMPLETE' if artifacts['scan_limited'] else 'PASS',
        'precheck_project_total_size', {'bytes': artifacts['total_bytes'], 'limit_bytes': 100 * 1024 * 1024,
            'possible_error_code': 'MATERIALIZATION_BUNDLE_TOO_LARGE'})
    if 'checksum_matches' in artifacts:
        report.emit('PASS' if artifacts['checksum_matches'] else 'FAIL', 'precheck_project_checksum', {
            'matches': artifacts['checksum_matches'], 'possible_error_code': 'MATERIALIZATION_BUNDLE_CONFLICT'})
    else:
        report.emit('SKIP', 'precheck_project_checksum', {'reason': '工程扫描未通过，不能计算可信校验值。'})
    if artifacts.get('project_yaml_invalid'):
        report.emit('FAIL', 'precheck_project_yaml', {'possible_error_code': 'MATERIALIZATION_BUNDLE_INVALID'})
    valid = artifacts.get('structure_build_marker_valid')
    status = ('INCOMPLETE' if valid is None else 'PASS' if valid else 'FAIL') if action == 'run-empty' else 'INFO'
    report.emit(status, 'precheck_structure_build_marker', {'valid': valid, 'build_action': action,
        'possible_error_code': 'MODEL_STRUCTURE_PROJECT_OBSOLETE',
        'note': '仅run-empty要求STRUCTURE_BUILD/schemaVersion=1/CREATE_ONLY；普通build不要求该标记。'})


def run_dbt_diagnostics(args, report):
    report.emit('INFO', 'scope', {'version': VERSION, 'script_sha256': sha256_file(Path(__file__)),
        'collected_at_utc': datetime.now(timezone.utc).isoformat(), 'stack_root': str(args.stack_root),
        'host': os.uname().nodename, 'kernel': os.uname().release, 'architecture': os.uname().machine,
        'writes': '仅本日志文件；无构建、重启、安装、配置修改、业务SQL、profile或XCom读取。',
        'log_policy': '仅白名单字段和固定错误标记，无原始日志/SQL/环境变量转储。'})
    if shutil.which('docker') is None:
        report.emit('INCOMPLETE', 'docker', {'reason': 'docker_not_found'})
        return
    raw = report.command('docker_version', ['docker', 'version', '--format', '{{json .Server}}'])
    if raw:
        value = json.loads(raw)
        report.emit('INFO', 'docker_version', {k: value.get(k) for k in ('Version', 'ApiVersion', 'Os', 'Arch', 'KernelVersion')})
    if shutil.which('getenforce'):
        enforce = report.command('selinux', ['getenforce'])
        if enforce and enforce.strip() in ('Enforcing', 'Permissive', 'Disabled'):
            report.emit('INFO', 'selinux', {'mode': enforce.strip()})
    collect_kysec_status(report)
    for path in (args.stack_root, Path('/dev/shm'), Path('/var/tmp')):
        if path.is_dir():
            usage = shutil.disk_usage(str(path))
            s = os.statvfs(str(path))
            report.emit('WARN' if usage.free < 100 * 1024 * 1024 or s.f_favail == 0 else 'INFO', 'host_capacity',
                {'path': str(path), 'total_bytes': usage.total, 'free_bytes': usage.free, 'free_inodes': s.f_favail})
    if Path('/proc/meminfo').is_file():
        memory = {}
        for line in Path('/proc/meminfo').read_text().splitlines():
            key, _, value = line.partition(':')
            if key in ('MemTotal', 'MemAvailable', 'MemFree', 'SwapTotal', 'SwapFree'):
                memory[key] = value.strip()
        report.emit('INFO', 'host_memory', memory)
    report.emit('INFO', 'declared_deployment_mode', read_deployment_mode(args.stack_root))
    versions = read_versions(args.stack_root)
    report.emit('INFO', 'declared_images', versions)
    for key in ('IMAGE_DBT', 'IMAGE_AIRFLOW'):
        formal_ref, env_ref = versions.get('imgversion.conf:' + key), versions.get('.env:' + key)
        if formal_ref and env_ref:
            report.emit('PASS' if formal_ref == env_ref else 'FAIL', 'env_vs_imgversion:' + key,
                        {'formal': formal_ref, 'env': env_ref})
    if args.reference_root:
        report.emit('INFO', 'reference_declared_images', read_versions(args.reference_root))
    compose = args.stack_root / 'docker-compose.legacy.yml'
    if compose.is_file():
        selected, block = False, []
        for line in compose.read_text(errors='replace').splitlines():
            if re.match(r'^  dts-dbt:\s*$', line):
                selected = True
            elif selected and re.match(r'^  [A-Za-z0-9_-]+:', line):
                break
            if selected:
                block.append(line)
        report.emit('INFO', 'installed_legacy_compose', {'sha256': sha256_file(compose),
            'dbt_service_found': bool(block), 'dbt_seccomp_unconfined_in_source': any('seccomp=unconfined' in line and not line.lstrip().startswith('#') for line in block),
            'note': '仅源码提示；实际生效配置以docker inspect为准，不输出完整Compose或环境变量。'})
    actual_files = runtime_hashes(report, args.stack_root, args.reference_root)
    dbt = inspect_container(report, args.dbt_container)
    scheduler = inspect_container(report, args.scheduler_container)
    if dbt is None:
        report.emit('INCOMPLETE', 'dbt_checks', {'reason': 'dbt_container_unavailable'})
        return
    image_details(report, dbt['Image'])
    tag = image_details(report, dbt['Config']['Image'])
    if tag:
        report.emit('PASS' if tag['Id'] == dbt['Image'] else 'FAIL', 'running_image_vs_current_tag',
                    {'running_id': dbt['Image'], 'tag_id': tag['Id']})
    formal = versions.get('imgversion.conf:IMAGE_DBT')
    if formal:
        report.emit('PASS' if formal == dbt['Config']['Image'] else 'FAIL', 'image_name_vs_imgversion',
                    {'declared': formal, 'running_ref': dbt['Config']['Image'], 'note': '名称相同不等于镜像内容相同。'})
    if args.expected_dbt_image_id:
        report.emit('PASS' if args.expected_dbt_image_id == dbt['Image'] else 'FAIL', 'image_vs_delivery_id',
                    {'expected': args.expected_dbt_image_id, 'running': dbt['Image'], 'note': '须使用现场架构对应的正式交付镜像ID。'})
    else:
        report.emit('SKIP', 'image_vs_delivery_id', {'reason': '未提供--expected-dbt-image-id，不能证明与交付镜像一致。'})
    source_by_dest = {m['Destination']: m for m in dbt.get('Mounts', [])}
    for dest, writable in (('/opt/dbt', True), ('/run/dts-dbt-runtime', False)):
        mount = source_by_dest.get(dest)
        report.emit('PASS' if mount and mount['RW'] == writable else 'FAIL', 'required_mount:' + dest,
                    {'present': bool(mount), 'rw': mount.get('RW') if mount else None, 'expected_rw': writable})
    project_mount = source_by_dest.get('/opt/dbt')
    if project_mount:
        report.emit('PASS' if Path(project_mount['Source']).resolve() == (args.stack_root / 'services/dts-dbt').resolve() else 'WARN',
                    'dbt_host_project_path', {'actual': project_mount['Source'], 'expected': str(args.stack_root / 'services/dts-dbt')})
    if not dbt['State']['Running']:
        report.emit('INCOMPLETE', 'dbt_probes', {'reason': 'container_not_running'})
        return
    raw = report.command('verifier_test_x', ['docker', 'exec', args.dbt_container, 'sh', '-c',
        'if [ -x /usr/local/bin/verify-dbt-runtime ]; then echo X_OK; else echo X_FAIL; fi'])
    x_ok = raw.strip() == 'X_OK' if raw else None
    report.emit('PASS' if x_ok else 'FAIL' if x_ok is False else 'INCOMPLETE', 'verifier_test_x', {'x_ok': x_ok})
    probe = report.probe('dbt_runtime', args.dbt_container, DBT_PROBE,
                         {'DIAG_MACROS': json.dumps([p.split('/macros/', 1)[1] for p in RUNTIME_FILES if '/macros/' in p])})
    if probe:
        claude_runtime_prechecks(report, probe, args.build_action)
        missing = [name for name, value in probe['files'].items() if value.get('error_type')]
        report.emit('FAIL' if missing else 'PASS', 'runtime_file_availability', {'unavailable': missing})
        if not probe['flock_available']:
            report.emit('FAIL', 'execution_lock', {'reason': 'flock_unavailable'})
        thread_ok = probe['thread_probe']['ok']
        report.emit('PASS' if thread_ok else 'FAIL', 'thread_creation', {'ok': thread_ok,
            'note': '失败仅证明无法创建线程；结合seccomp、pids、内存及ulimit判断，不能单独认定seccomp。'})
        expected = actual_files['services/dts-dbt/run-model-build.sh'].get('sha256')
        observed = probe['files']['/opt/dbt/run-model-build.sh'].get('sha256')
        report.emit('PASS' if expected and observed == expected else 'FAIL', 'container_wrapper_vs_host',
                    {'host_sha256': expected, 'container_sha256': observed})
    raw = report.command('verifier_direct', ['docker', 'exec', '-e', 'PYTHONDONTWRITEBYTECODE=1',
        args.dbt_container, '/usr/local/bin/verify-dbt-runtime', '--verify-install'])
    verifier_ok = False
    if raw is not None:
        for line in raw.splitlines():
            try:
                value = json.loads(line)
            except ValueError:
                continue
            if isinstance(value, dict) and value.get('status') == 'PASS':
                verifier_ok = True
                report.emit('PASS', 'verifier_direct', {k: value.get(k) for k in
                    ('status', 'platform', 'dbtCoreVersion', 'dbtPostgresVersion', 'requirementsLockSha256', 'lockedDistributionCount')})
        if not verifier_ok:
            report.emit('INCOMPLETE', 'verifier_direct', {'reason': 'no_PASS_receipt', 'markers': log_markers(raw)})
    security = dbt['HostConfig'].get('SecurityOpt') or []
    unconfined = any(x in ('seccomp=unconfined', 'seccomp:unconfined') for x in security) or dbt['HostConfig'].get('Privileged')
    if x_ok is False and verifier_ok:
        report.emit('WARN', 'test_x_disagrees_with_execution', {'security_opt': security,
            'note': '文件能直接执行，但test -x失败。优先核查旧Docker/内核安全策略兼容；不能据此判定文件缺失或镜像错误。'})
    if not unconfined:
        report.emit('WARN', 'seccomp_configuration', {'security_opt': security,
            'note': '未见seccomp=unconfined；旧Docker ARM64是已知排查方向，仍需与本次失败及线程/执行探测关联。'})
    # Detect platform/scheduler mounts for this same Compose project; never inspect another stack by guessing a name.
    project = (dbt['Config'].get('Labels') or {}).get('com.docker.compose.project')
    if project:
        names = report.command('platform_discovery', ['docker', 'ps', '-a', '--filter', 'label=com.docker.compose.project=' + project,
            '--filter', 'label=com.docker.compose.service=dts-platform', '--format', '{{.Names}}'])
        if names and len(names.splitlines()) == 1:
            platform = inspect_container(report, names.strip())
            if platform and project_mount:
                mounts = {m['Destination']: m for m in platform.get('Mounts', [])}
                other = mounts.get('/opt/dts/dbt')
                same = bool(other and Path(other['Source']).resolve() == Path(project_mount['Source']).resolve())
                report.emit('PASS' if same else 'FAIL', 'platform_dbt_project_visibility',
                    {'same_host_source': same, 'platform_source': other.get('Source') if other else None,
                     'dbt_source': project_mount['Source']})
    if scheduler and scheduler['State']['Running']:
        scheduler_probe = report.probe('scheduler_runtime_file', args.scheduler_container, r'''
import hashlib, json, stat
from pathlib import Path
p = Path('/opt/airflow/extra/dts_runtime/dbt_task_factory.py')
out = {}
try:
    s = p.stat()
    out = {'mode': oct(stat.S_IMODE(s.st_mode)), 'bytes': s.st_size}
    if s.st_size <= 2 * 1024 * 1024:
        raw = p.read_bytes()
        out['sha256'] = hashlib.sha256(raw).hexdigest()
        out['output_relay_present'] = b'class _DbtOutputRelay' in raw
except OSError as error:
    out = {'error_type': type(error).__name__, 'errno': error.errno}
print('DTS_DIAG_JSON=' + json.dumps(out))
''')
        expected = actual_files['services/dts-airflow/extra/dts_runtime/dbt_task_factory.py'].get('sha256')
        if scheduler_probe:
            report.emit('PASS' if expected and expected == scheduler_probe.get('sha256') else 'FAIL',
                'scheduler_factory_vs_host', {'host_sha256': expected, 'container_sha256': scheduler_probe.get('sha256')})
    if scheduler:
        env = dict(x.split('=', 1) for x in scheduler['Config'].get('Env', []) if '=' in x)
        selected_name = env.get('DTS_DBT_RUNTIME_CONTAINER_NAME') or 'dts-dbt'
        report.emit('PASS' if selected_name == args.dbt_container else 'WARN', 'scheduler_dbt_target',
                    {'configured_container_name': selected_name, 'diagnosed_container_name': args.dbt_container})
    identity = None
    if args.job_id or args.run_id:
        identity = report.probe('airflow_exact_run', args.scheduler_container, AIRFLOW_PROBE,
            {'DIAG_JOB': str(args.job_id) if args.job_id else '', 'DIAG_DAG': args.dag_id, 'DIAG_RUN': args.run_id or ''})
        if identity and identity.get('tasks'):
            failed = [{k: task.get(k) for k in ('task_id', 'attempt', 'state', 'started_at', 'ended_at')}
                      for task in identity['tasks'] if task.get('state') in ('failed', 'upstream_failed')]
            report.emit('FAIL' if failed else 'INFO', 'associated_task_failures', {'tasks': failed})
        if identity and identity.get('identity_unresolved'):
            report.emit('INCOMPLETE', 'run_identity', {'reason': 'job未唯一关联，可能重试/清除覆盖了job_id；请提供准确DagRun，不能改选最新任务。'})
    else:
        report.emit('SKIP', 'airflow_exact_run', {'reason': '未指定--job-id或--run-id；不自动选择最新运行。'})
    checksum = args.bundle_checksum
    run = identity.get('run', {}) if identity else {}
    resolved = run.get('bundleChecksum')
    if checksum and resolved and checksum != resolved:
        report.emit('FAIL', 'bundle_identity', {'supplied': checksum, 'run_checksum': resolved,
            'note': '两者不同，停止产物检查，避免串用运行证据。'})
        checksum = None
    elif resolved:
        checksum = resolved
    if args.latest_project:
        latest = report.probe('latest_project_selection', args.dbt_container, LATEST_PROJECT_PROBE)
        if latest and latest.get('checksum'):
            checksum = latest['checksum']
            report.emit('WARN', 'latest_project_identity', {'checksum': checksum,
                'note': '按工程目录mtime选择，未关联Airflow任务；只能作为排查线索，不能证明它就是失败的那次构建。'})
        else:
            report.emit('INCOMPLETE', 'latest_project_identity', {'reason': '没有可唯一选择的完整工程，或目录扫描达到上限。'})
    if checksum:
        artifacts = report.probe('exact_project_artifacts', args.dbt_container, ARTIFACT_PROBE,
            {'DIAG_CHECKSUM': checksum, 'DIAG_RUN_GROUP': run.get('pipelineRunGroupId', '')})
        if artifacts:
            claude_project_prechecks(report, artifacts, args.build_action)
            if artifacts.get('run_identity_required'):
                report.emit('INCOMPLETE', 'run_artifact_identity', {'note': '本版本按run group隔离产物；请指定--job-id或--run-id，不能用最新工程代替本次运行。'})
            if artifacts.get('artifact_path_invalid'):
                report.emit('FAIL', 'run_artifact_path', {'reason': 'symlink_in_run_output_path'})
            for key in ('exists', 'checksum_matches'):
                if key in artifacts:
                    report.emit('PASS' if artifacts[key] else 'FAIL', 'project_' + key, {key: artifacts[key]})
            for key in ('symlink', 'parent_symlink', 'symlink_count', 'files_over_5m', 'scan_limited'):
                if artifacts.get(key):
                    report.emit('FAIL', 'project_' + key, {key: artifacts[key]})
            for name, value in artifacts.get('artifacts', {}).items():
                valid = value.get('json_object') and value.get('nodes_type_valid' if name == 'manifest.json' else 'results_type_valid')
                report.emit('PASS' if valid else 'FAIL', 'artifact_shape:' + name,
                    {'valid': bool(valid), 'note': '仅结构与可读性检查，不等于平台完整业务校验或本次构建成功。'})
        report.emit('INFO', 'artifact_interpretation', {'note': '文件存在/缺失不单独证明本次dbt启动与否。比较attempt时间、generated_at、invocation_id；终态profile已清理可以是正常现象。'})
    else:
        report.emit('SKIP', 'exact_project_artifacts', {'reason': '没有可信的本次bundleChecksum；需要检查最新工程可显式加--latest-project。'})
    if scheduler and scheduler['State']['Running']:
        cmd = ['docker', 'logs', '--timestamps', '--tail', '2000', '--since', args.since]
        correlated = False
        if identity and identity.get('tasks'):
            task = next((x for x in identity['tasks'] if x['task_id'] == 'dbt_build'), None)
            if task and task.get('started_at') and task.get('ended_at'):
                start = datetime.fromisoformat(task['started_at']) - timedelta(minutes=1)
                end = datetime.fromisoformat(task['ended_at']) + timedelta(minutes=1)
                cmd = ['docker', 'logs', '--timestamps', '--tail', '2000', '--since', start.isoformat(), '--until', end.isoformat()]
                correlated = True
        # docker logs puts container stderr on the host stderr stream too.
        # The dedicated call merges both streams without writing raw output to disk.
        try:
            result = subprocess.run(cmd + [args.scheduler_container], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                    universal_newlines=True, encoding='utf-8', errors='replace', timeout=args.timeout)
            report.emit('INFO' if result.returncode == 0 else 'INCOMPLETE', 'scheduler_log_markers',
                {'returncode': result.returncode, 'task_time_window': correlated, 'tail_limit': 2000,
                 'markers': log_markers(result.stdout),
                 'note': '仅时间窗口候选，可能混入并发任务；重建前的容器stdout可能已经丢失。'})
        except (subprocess.TimeoutExpired, OSError) as error:
            report.emit('INCOMPLETE', 'scheduler_log_markers', {'error_type': type(error).__name__})


def parse_args(argv=None):
    parser = argparse.ArgumentParser(
        description='只读收集dbt/Airflow诊断，生成权限0600的白名单日志；Python3.7+，无需联网。',
        epilog='示例: python3 dts-dbt-diagnose.py --job-id 835；不知道job时省略。退出码0=无FAIL/INCOMPLETE，1=发现FAIL，2=采集有未完成项。WARN/SKIP须人工核对。')
    parser.add_argument('--stack-root', type=Path, default=Path('/data/dts-stack'))
    parser.add_argument('--dbt-container', default='dts-dbt')
    parser.add_argument('--scheduler-container', default='dts-airflow-scheduler')
    identity = parser.add_mutually_exclusive_group()
    identity.add_argument('--job-id', type=int, help='本次失败日志里的job，例如835；查不到时不选最新记录')
    identity.add_argument('--run-id', help='准确Airflow DagRun ID，须配合--dag-id')
    parser.add_argument('--dag-id', default='dts_release_build_postgres_primary')
    parser.add_argument('--latest-project', action='store_true', help='显式检查mtime最新的工程；不关联失败任务，不能与job/run/checksum同时使用')
    parser.add_argument('--build-action', choices=('build', 'run-empty'), default='build', help='本次操作类型；run-empty额外要求结构构建标记，默认build')
    parser.add_argument('--bundle-checksum', help='本次构建工程的64位checksum；可与查到的运行交叉核验')
    parser.add_argument('--reference-root', type=Path, help='同版本正式包中含imgversion.conf/services的根目录，仅对比不复制')
    parser.add_argument('--expected-dbt-image-id', help='现场架构对应正式交付清单里的sha256镜像ID')
    parser.add_argument('--since', default='24h', help='未关联到任务时scheduler日志范围，默认24h；最多取2000行')
    parser.add_argument('--timeout', type=int, default=30, help='单项命令超时秒数，默认30')
    parser.add_argument('--output', type=Path, help='日志路径，必须不存在；默认/var/tmp/dts-dbt-diagnose-时间-pid.log')
    args = parser.parse_args(argv)
    if args.latest_project and (args.job_id is not None or args.run_id or args.bundle_checksum):
        parser.error('--latest-project不能与--job-id/--run-id/--bundle-checksum混用')
    if args.job_id is not None and args.job_id < 1:
        parser.error('--job-id必须是正整数')
    if args.bundle_checksum and not CHECKSUM.fullmatch(args.bundle_checksum):
        parser.error('--bundle-checksum必须是64位小写十六进制')
    if args.expected_dbt_image_id and not IMAGE_ID.fullmatch(args.expected_dbt_image_id):
        parser.error('--expected-dbt-image-id格式必须为sha256:加64位十六进制')
    if not 1 <= args.timeout <= 300:
        parser.error('--timeout范围为1..300')
    for value in (args.dbt_container, args.scheduler_container):
        if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,127}', value):
            parser.error('容器名包含不支持的字符')
    if args.output is None:
        args.output = Path('/var/tmp/dts-dbt-diagnose-{}-{}.log'.format(datetime.now().strftime('%Y%m%d-%H%M%S'), os.getpid()))
    return args


def main():
    args = parse_args()
    report = DiagnosticReport(args.output, args.timeout)
    try:
        run_dbt_diagnostics(args, report)
    except (OSError, ValueError, KeyError, TypeError) as error:
        # Script boundary: preserve completed sections; no raw exception may leak secrets.
        report.emit('INCOMPLETE', 'collector_failed', {'error_type': type(error).__name__})
    finally:
        summary = dict(report.statuses)
        report.emit('INFO', 'summary', {'counts': summary,
            'note': 'PASS只代表对应检查；SKIP/INCOMPLETE不是通过。该日志不等于模型构建验收。'})
        report.stream.close()
    print('诊断日志：{}'.format(args.output))
    return 2 if report.statuses['INCOMPLETE'] else 1 if report.statuses['FAIL'] else 0


if __name__ == '__main__':
    sys.exit(main())
