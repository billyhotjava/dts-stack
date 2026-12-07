#!/usr/bin/env python3
"""Verify the OM dbt package using the repository's offline packer and isolated PostgreSQL."""
import argparse
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
from datetime import date, timedelta


MODEL = Path(__file__).resolve().parent
OM = MODEL.parent
REPO = OM.parents[4]
FIXTURE = OM / '02-ingestion/ods_om_ticket.csv'
CHECKER = 'com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck'
BOOT_LOADER = 'org.springframework.boot.loader.launch.PropertiesLauncher'


def run(args, **kwargs):
    return subprocess.run(args, check=True, text=True, **kwargs)


def capture(args, **kwargs):
    return run(args, stdout=subprocess.PIPE, **kwargs).stdout.strip()


def digest(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def write_json(file, payload):
    file.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')


def expected_counts(rows):
    snapshot = date.fromisoformat(rows[0]['snapshot_date'])
    first_day = (snapshot - timedelta(days=29)).isoformat()
    return {
        'snapshot_date': snapshot.isoformat(),
        'ticket_count': len(rows),
        'created_30d': sum(first_day <= row['created_date'] <= snapshot.isoformat() for row in rows),
        'closed_30d': sum(
            row['status_code'] in ('RESOLVED', 'CLOSED') and first_day <= row['closed_date'] <= snapshot.isoformat()
            for row in rows
        ),
        'open_count': sum(row['status_code'] in ('OPEN', 'IN_PROGRESS') for row in rows),
        'overdue_count': sum(
            row['status_code'] in ('OPEN', 'IN_PROGRESS') and bool(row['due_date'])
            and row['due_date'] < snapshot.isoformat()
            for row in rows
        ),
        'high_priority_open_count': sum(
            row['status_code'] in ('OPEN', 'IN_PROGRESS') and row['priority_code'] in ('P1', 'P2')
            for row in rows
        ),
    }


def exercise_database(work, project, pg_image, dbt_image):
    profile = work / 'profiles.yml'
    profile.write_text(
        'dts:\n  target: offline\n  outputs:\n    offline:\n      type: postgres\n'
        '      host: 127.0.0.1\n      port: 5432\n      user: postgres\n'
        '      password: isolated\n      dbname: om_validation\n      schema: public\n      threads: 2\n',
        encoding='utf-8',
    )
    pg = capture([
        'docker', 'run', '--detach', '--rm', '--network', 'none',
        '-e', 'POSTGRES_PASSWORD=isolated', '-e', 'POSTGRES_DB=om_validation', pg_image,
    ])

    def psql(statement):
        return capture(
            ['docker', 'exec', '-i', pg, 'psql', '-XqAt', '-v', 'ON_ERROR_STOP=1',
             '-U', 'postgres', '-d', 'om_validation'],
            input=statement,
        )

    def dbt(*args):
        run([
            'docker', 'run', '--rm', '--network', f'container:{pg}',
            '--user', f'{os.getuid()}:{os.getgid()}',
            '-e', 'HOME=/tmp', '-e', 'DBT_SEND_ANONYMOUS_USAGE_STATS=false',
            '-v', f'{project}:/workspace', '-v', f'{profile}:/profiles/profiles.yml:ro',
            '-w', '/workspace', '--entrypoint', 'dbt', dbt_image,
            *args, '--profiles-dir', '/profiles',
        ])

    table_contract = json.loads((project / 'file-ods-contract.json').read_text(encoding='utf-8'))
    fields = table_contract['tables'][0]['businessColumns']

    def load(rows, execution):
        content = io.StringIO()
        writer = csv.writer(content, lineterminator='\n')
        for index, row in enumerate(rows, 1):
            writer.writerow([*(row[field] for field in fields), execution, 'ods_om_ticket.csv', index])
        copy_fields = ', '.join(fields + ['_dts_execution_id', '_dts_source_file', '_dts_row_number'])
        psql(f'COPY public.ods_om_ticket ({copy_fields}) FROM STDIN WITH (FORMAT CSV);\n' +
             content.getvalue() + '\\.\n')

    def stats():
        return json.loads(psql("""
            select row_to_json(summary)
            from (
                select max(snapshot_date) as snapshot_date,
                    count(*) as ticket_count,
                    count(*) filter (where is_created_last_30_days) as created_30d,
                    count(*) filter (where is_closed_last_30_days) as closed_30d,
                    count(*) filter (where is_open) as open_count,
                    count(*) filter (where is_overdue) as overdue_count,
                    count(*) filter (where is_open and is_high_priority) as high_priority_open_count
                from public.biz_ads_om_ticket
            ) summary;
        """))

    try:
        for _ in range(40):
            ready = subprocess.run(
                ['docker', 'exec', pg, 'pg_isready', '-q', '-h', '127.0.0.1', '-U', 'postgres'],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            )
            if ready.returncode == 0:
                break
            time.sleep(0.5)
        else:
            raise RuntimeError('Validation PostgreSQL did not become ready')

        with FIXTURE.open(encoding='utf-8-sig', newline='') as handle:
            reader = csv.DictReader(handle)
            if reader.fieldnames != fields:
                raise ValueError('Fixture CSV header differs from the ODS table contract')
            rows = list(reader)
        expected = expected_counts(rows)
        dbt('run', '--select', 'ods_om_ticket')
        load(rows, 'fixture-first')
        dbt('build')
        first = stats()
        if first != expected:
            raise RuntimeError(f'ADS did not reconcile to fixture: {first} != {expected}')
        load(rows, 'fixture-reimport')
        dbt('build')
        second = stats()
        raw_rows = int(psql('select count(*) from public.ods_om_ticket;'))
        if second != first or raw_rows != 2 * len(rows):
            raise RuntimeError(f'Same-file reimport changed ADS or lost ODS history: {second}, {raw_rows}')
        dbt('docs', 'generate')
        return {
            'postgresVersion': psql('show server_version;'),
            'validatedBuilds': 2,
            'fixtureRows': len(rows),
            'odsRowsAfterReimport': raw_rows,
            'adsReconciledMetrics': second,
        }
    finally:
        run(['docker', 'stop', pg], stdout=subprocess.DEVNULL)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--platform-jar', type=Path, required=True)
    parser.add_argument('--output-dir', type=Path, default=OM / '06-delivery')
    options = parser.parse_args()
    jar = options.platform_jar.resolve(strict=True)
    output = options.output_dir.resolve()
    output.mkdir(parents=True, exist_ok=True)
    archive_name = 'om-dbt-model-20261207-r1-local-validation.zip'
    archive = output / archive_name
    checksum = archive.with_suffix('.zip.sha256')
    report_path = output / 'om-platform-offline-check-20261207-r1.json'
    if any(path.exists() for path in [archive, checksum, report_path]):
        parser.error('choose an output directory without these delivery files')

    baseline = capture(['git', '-C', str(REPO), 'rev-parse', 'HEAD'])
    version_file = capture(['git', '-C', str(REPO), 'show', 'HEAD:imgversion.conf'])
    images = dict(line.split('=', 1) for line in version_file.splitlines()
                  if line.startswith(('IMAGE_POSTGRES=', 'IMAGE_DBT=')))
    check_args = ['java', f'-Dloader.main={CHECKER}', '-cp', str(jar), BOOT_LOADER, '--format', 'json']

    with tempfile.TemporaryDirectory(prefix='om-model-') as temporary:
        work = Path(temporary)
        project = work / 'project'
        shutil.copytree(MODEL / 'dbt', project, ignore=shutil.ignore_patterns('target', 'logs', 'dbt_packages'))
        inputs = {
            file.relative_to(project).as_posix(): digest(file)
            for file in sorted(project.rglob('*')) if file.is_file()
        }
        provenance = {
            'sourceBaselineCommit': baseline,
            'sourceState': 'LOCAL_WORKTREE_VALIDATION',
            'canonicalSource': (MODEL / 'dbt').relative_to(REPO).as_posix(),
            'inputs': inputs,
            'fixtureSha256': digest(FIXTURE),
        }
        write_json(project / 'source-provenance.json', provenance)
        test_report = exercise_database(work, project, images['IMAGE_POSTGRES'], images['IMAGE_DBT'])
        manifest = json.loads((project / 'target/manifest.json').read_text(encoding='utf-8'))
        test_report['dbtVersion'] = manifest['metadata']['dbt_version']
        test_report['dockerArchitecture'] = capture(['docker', 'image', 'inspect', '--format',
                                                     '{{.Architecture}}', images['IMAGE_DBT']])
        test_report['dockerImages'] = images
        test_report['platformJarSha256'] = digest(jar)
        test_report['dataTestsPerBuild'] = sum(node['resource_type'] == 'test' for node in manifest['nodes'].values())

        # Whitelist the two offline artifacts for the repository packer.
        for artifact in (project / 'target').iterdir():
            if artifact.name in {'manifest.json', 'catalog.json'}:
                continue
            if artifact.is_dir():
                shutil.rmtree(artifact)
            else:
                artifact.unlink()
        packed = work / archive.name
        pack_run = subprocess.run([*check_args, '--pack', str(packed), str(project)],
                                  capture_output=True, text=True)
        if pack_run.returncode != 0:
            raise RuntimeError(f'Offline pack failed:\n{pack_run.stdout}\n{pack_run.stderr}')
        check_report = json.loads(capture([*check_args, str(packed)]))
        if check_report['errors'] or check_report['warnings']:
            raise RuntimeError(f'Offline package has findings: {check_report}')
        archive_hash = digest(packed)
        if archive_hash != json.loads(pack_run.stdout)['archiveSha256']:
            raise RuntimeError('Packed bytes differ from packer checksum')
        check_report['archive'] = archive.name
        check_report['archiveSha256'] = archive_hash
        check_report['localVerification'] = test_report
        shutil.copyfile(packed, archive)
        checksum.write_text(f'{archive_hash}  {archive.name}\n', encoding='utf-8')
        write_json(report_path, check_report)
        print(json.dumps(check_report, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
