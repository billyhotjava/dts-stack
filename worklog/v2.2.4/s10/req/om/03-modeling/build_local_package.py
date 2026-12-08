#!/usr/bin/env python3
"""Verify the OM v2 annual achievement dbt package and current/ screen SQLs using isolated PostgreSQL and DTS offline packer."""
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


MODEL = Path(__file__).resolve().parent
OM = MODEL.parent
REPO = OM.parents[4]
INGESTION = OM / '02-ingestion'
CURRENT_SCREENS = OM / '05-applications/current/v1'
CHECKER = 'com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck'
BOOT_LOADER = 'org.springframework.boot.loader.launch.PropertiesLauncher'

EXPECTED_ADS_SUMMARY = {
    'snapshot_date': '2026-12-31',
    'build_system_count': 3,
    'build_milestone_count': 34,
    'build_interface_count': 16,
    'build_master_data_wan': 1.8,
    'build_report_count': 42,
    'security_closed_tickets': 188,
    'security_inspection_tickets': 135,
    'security_remediation_tickets': 53,
    'firewall_block_logs': 18240,
    'audit_review_logs': 128,
    'siem_closed_events': 36,
    'ops_closed_tickets': 585,
    'ops_major_recoveries': 8,
    'ops_install_devices': 246,
    'ops_install_runs': 268,
    'ops_loan_services': 320,
    'ops_config_changes': 36,
    'core_availability_pct': 99.95,
    'backup_task_count': 118,
    'prod_release_count': 21,
    'research_major_projects': 1,
    'research_subtopics': 3,
    'research_completed_tasks': 12,
    'research_approved_deliverables': 6,
    'research_joint_test_nodes': 18,
    'team_headcount': 18,
    'team_ab_coverage_pct': 100,
    'team_empowered_depts': 12,
}


def run(args, **kwargs):
    return subprocess.run(args, check=True, text=True, **kwargs)


def capture(args, **kwargs):
    return run(args, stdout=subprocess.PIPE, **kwargs).stdout.strip()


def digest(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def write_json(file, payload):
    file.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')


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
    table_specs = table_contract['tables']

    def load_all(execution):
        loaded = {}
        for spec in table_specs:
            tname = spec['name']
            fields = spec['businessColumns']
            fixture_path = INGESTION / spec['fileName']
            with fixture_path.open(encoding='utf-8-sig', newline='') as handle:
                reader = csv.DictReader(handle)
                if reader.fieldnames != fields:
                    raise ValueError(f'Fixture CSV header for {tname} differs from file-ods-contract.json')
                rows = list(reader)
            content = io.StringIO()
            writer = csv.writer(content, lineterminator='\n')
            for index, row in enumerate(rows, 1):
                writer.writerow([*(row[field] for field in fields), execution, spec['fileName'], index])
            copy_fields = ', '.join(fields + ['_dts_execution_id', '_dts_source_file', '_dts_row_number'])
            psql(f'COPY public.{tname} ({copy_fields}) FROM STDIN WITH (FORMAT CSV);\n' +
                 content.getvalue() + '\\.\n')
            loaded[tname] = len(rows)
        return loaded

    def stats():
        return json.loads(psql("""
            select row_to_json(summary)
            from (
                select
                    (select to_char(max(snapshot_date), 'YYYY-MM-DD') from public.biz_ads_om_ticket) as snapshot_date,
                    (select count(distinct system_code) from public.biz_ads_om_build_milestone) as build_system_count,
                    (select count(*) filter (where acceptance_status = 'ACCEPTED') from public.biz_ads_om_build_milestone) as build_milestone_count,
                    (select coalesce(sum(interface_count), 0) from public.biz_ads_om_build_empower) as build_interface_count,
                    (select round(coalesce(sum(master_data_count), 0) / 10000.0, 1) from public.biz_ads_om_build_empower) as build_master_data_wan,
                    (select coalesce(sum(online_report_count), 0) from public.biz_ads_om_build_empower) as build_report_count,
                    (select count(*) filter (where workstream_code = 'SECURITY' and is_closed) from public.biz_ads_om_ticket) as security_closed_tickets,
                    (select count(*) filter (where workstream_code = 'SECURITY' and ticket_type_code = 'INSPECTION' and is_closed) from public.biz_ads_om_ticket) as security_inspection_tickets,
                    (select count(*) filter (where workstream_code = 'SECURITY' and ticket_type_code = 'REMEDIATION' and is_closed) from public.biz_ads_om_ticket) as security_remediation_tickets,
                    (select coalesce(sum(record_count) filter (where log_domain_code = 'FW_BLOCK'), 0) from public.biz_ads_om_security_log) as firewall_block_logs,
                    (select coalesce(sum(record_count) filter (where log_domain_code = 'AUDIT_REVIEW'), 0) from public.biz_ads_om_security_log) as audit_review_logs,
                    (select coalesce(sum(record_count) filter (where log_domain_code = 'SIEM_CLOSED'), 0) from public.biz_ads_om_security_log) as siem_closed_events,
                    (select count(*) filter (where workstream_code = 'OPS' and is_closed) from public.biz_ads_om_ticket) as ops_closed_tickets,
                    (select count(*) filter (where workstream_code = 'OPS' and is_major_recovery and is_closed) from public.biz_ads_om_ticket) as ops_major_recoveries,
                    (select count(distinct asset_code) filter (where ledger_domain_code = 'INSTALL') from public.biz_ads_om_ops_ledger) as ops_install_devices,
                    (select count(*) filter (where ledger_domain_code = 'INSTALL') from public.biz_ads_om_ops_ledger) as ops_install_runs,
                    (select count(*) filter (where ledger_domain_code in ('DEVICE_LOAN', 'KEY_LOAN')) from public.biz_ads_om_ops_ledger) as ops_loan_services,
                    (select count(*) filter (where ledger_domain_code = 'CONFIG_CHANGE') from public.biz_ads_om_ops_ledger) as ops_config_changes,
                    (select round(sum(available_minutes) filter (where record_type_code = 'SYSTEM_DUTY' and is_core_sla) * 100.0 / nullif(sum(service_window_minutes) filter (where record_type_code = 'SYSTEM_DUTY' and is_core_sla), 0), 2) from public.biz_ads_om_team_governance) as core_availability_pct,
                    (select coalesce(sum(backup_task_count) filter (where record_type_code = 'SYSTEM_DUTY'), 0) from public.biz_ads_om_team_governance) as backup_task_count,
                    (select coalesce(sum(prod_release_count) filter (where record_type_code = 'SYSTEM_DUTY'), 0) from public.biz_ads_om_team_governance) as prod_release_count,
                    (select count(distinct major_project_code) from public.biz_ads_om_research_task) as research_major_projects,
                    (select count(distinct subtopic_code) from public.biz_ads_om_research_task) as research_subtopics,
                    (select count(*) filter (where task_status = 'COMPLETED') from public.biz_ads_om_research_task) as research_completed_tasks,
                    (select count(distinct deliverable_code) filter (where has_deliverable) from public.biz_ads_om_research_task) as research_approved_deliverables,
                    (select coalesce(sum(joint_test_nodes), 0) from public.biz_ads_om_research_task) as research_joint_test_nodes,
                    (select coalesce(sum(headcount) filter (where record_type_code = 'TEAM_GROUP'), 0) from public.biz_ads_om_team_governance) as team_headcount,
                    (select cast(round(count(*) filter (where record_type_code = 'SYSTEM_DUTY' and is_ab_covered) * 100.0 / nullif(count(*) filter (where record_type_code = 'SYSTEM_DUTY'), 0), 0) as integer) from public.biz_ads_om_team_governance) as team_ab_coverage_pct,
                    (select coalesce(sum(empowered_dept_count) filter (where record_type_code = 'TEAM_GROUP'), 0) from public.biz_ads_om_team_governance) as team_empowered_depts
            ) summary;
        """))

    def verify_current_screens():
        screen_files = sorted(CURRENT_SCREENS.glob('*.json'))
        verified_queries = 0
        static_default_widgets = 0
        for sf in screen_files:
            doc = json.loads(sf.read_text(encoding='utf-8'))
            for comp in doc.get('components', []):
                ds = comp.get('dataSource') or {}
                sql_cfg = ds.get('sqlConfig') or {}
                raw_query = (sql_cfg.get('query') or '').strip()
                if ds.get('type') == 'static' and raw_query:
                    static_default_widgets += 1
                if raw_query or ds.get('type') == 'sql' or ds.get('sourceType') == 'sql':
                    sql = raw_query.rstrip(';')
                    if not sql:
                        raise RuntimeError(f'Screen {sf.name} widget {comp["id"]} has empty sqlConfig.query')
                    row_cnt = int(psql(f'SELECT count(*) FROM ({sql}) _q;'))
                    if row_cnt <= 0:
                        raise RuntimeError(f'Screen {sf.name} widget {comp["id"]} returned 0 rows')
                    verified_queries += 1
        return {
            'screensVerified': len(screen_files),
            'sqlQueriesExecuted': verified_queries,
            'hybridStaticDefaultWidgets': static_default_widgets,
        }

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

        ods_names = [s['name'] for s in table_specs]
        dbt('run', '--select', *ods_names)
        loaded_first = load_all('fixture-first')
        dbt('build')
        first = stats()
        if first != EXPECTED_ADS_SUMMARY:
            raise RuntimeError(f'ADS did not reconcile to expected annual figures:\nactual={first}\nexpected={EXPECTED_ADS_SUMMARY}')

        load_all('fixture-reimport')
        dbt('build')
        second = stats()
        total_fixture_rows = sum(loaded_first.values())
        raw_rows = sum(int(psql(f'select count(*) from public.{t};')) for t in ods_names)
        if second != first or raw_rows != 2 * total_fixture_rows:
            raise RuntimeError(f'Same-file reimport changed ADS or lost ODS history: {second}, {raw_rows}')

        screen_verification = verify_current_screens()
        dbt('docs', 'generate')
        return {
            'postgresVersion': psql('show server_version;'),
            'validatedBuilds': 2,
            'odsTablesLoaded': loaded_first,
            'fixtureRowsTotal': total_fixture_rows,
            'odsRowsAfterReimport': raw_rows,
            'adsReconciledMetrics': second,
            'screenSqlVerification': screen_verification,
        }
    finally:
        run(['docker', 'stop', pg], stdout=subprocess.DEVNULL)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--platform-jar', type=Path, required=True)
    parser.add_argument('--output-dir', type=Path, default=OM / '06-delivery')
    parser.add_argument('--release-tag', type=str, default='20261208-r1')
    options = parser.parse_args()
    jar = options.platform_jar.resolve(strict=True)
    output = options.output_dir.resolve()
    output.mkdir(parents=True, exist_ok=True)
    archive_name = f'om-dbt-model-{options.release_tag}-local-validation.zip'
    archive = output / archive_name
    checksum = archive.with_suffix('.zip.sha256')
    report_path = output / f'om-platform-offline-check-{options.release_tag}.json'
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
        contract = json.loads((project / 'file-ods-contract.json').read_text(encoding='utf-8'))
        fixture_hashes = {
            spec['fileName']: digest(INGESTION / spec['fileName'])
            for spec in contract['tables']
        }
        inputs = {
            file.relative_to(project).as_posix(): digest(file)
            for file in sorted(project.rglob('*')) if file.is_file()
        }
        provenance = {
            'sourceBaselineCommit': baseline,
            'sourceState': 'LOCAL_WORKTREE_VALIDATION',
            'canonicalSource': (MODEL / 'dbt').relative_to(REPO).as_posix(),
            'inputs': inputs,
            'fixtureSha256': fixture_hashes,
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
            raise RuntimeError(f'Offline package has findings: {json.dumps(check_report, ensure_ascii=False, indent=2)}')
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
