"""Verify the current delivery index without changing assets or contacting a database.

Run with Python 3.7+ from this directory. --origins also checks committed input bytes.
The branch's actual TypeScript screen contract is checked by check_screens.cjs.
"""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import argparse
import csv
import hashlib
import io
import json
import re
import subprocess
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET


def sha(data):
    return hashlib.sha256(data).hexdigest()


def xlsx_rows(path):
    ns = {'s': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
    with zipfile.ZipFile(str(path)) as archive:
        shared = []
        if 'xl/sharedStrings.xml' in archive.namelist():
            shared = [''.join(n.itertext()) for n in ET.fromstring(archive.read('xl/sharedStrings.xml')).findall('s:si', ns)]
        book = ET.fromstring(archive.read('xl/workbook.xml'))
        sheet = book.find('s:sheets/s:sheet', ns)
        rid = sheet.get('{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id')
        rels = ET.fromstring(archive.read('xl/_rels/workbook.xml.rels'))
        target = next(r.get('Target') for r in rels if r.get('Id') == rid)
        target = target.lstrip('/') if target.startswith('/') else 'xl/' + target
        rows = []
        for row in ET.fromstring(archive.read(target)).findall('s:sheetData/s:row', ns):
            cells = {}
            for cell in row.findall('s:c', ns):
                assert cell.find('s:f', ns) is None, 'Formula in import workbook: ' + str(path)
                assert cell.get('t') != 'e', 'Error in import workbook: ' + str(path)
                col = 0
                for letter in re.match(r'[A-Z]+', cell.get('r')).group():
                    col = col * 26 + ord(letter) - 64
                val = cell.find('s:v', ns)
                value = val.text or '' if val is not None else ''
                if cell.get('t') == 's':
                    value = shared[int(value)]
                elif cell.get('t') == 'inlineStr':
                    value = ''.join(cell.find('s:is', ns).itertext()) if cell.find('s:is', ns) is not None else ''
                elif cell.get('t') == 'b':
                    value = 'true' if value == '1' else 'false'
                cells[col - 1] = value
            if cells:
                rows.append([cells.get(i, '') for i in range(max(cells) + 1)])
        width = len(rows[0])
        return [r + [''] * (width - len(r)) for r in rows]


def model_info(path):
    with zipfile.ZipFile(str(path)) as archive:
        assert archive.testzip() is None, 'ZIP CRC failed'
        names = archive.namelist()
        assert len(names) == len(set(names)), 'Duplicate ZIP entries'
        assert all(not n.startswith('/') and '..' not in Path(n).parts for n in names)
        assert not any(Path(n).name == 'profiles.yml' for n in names), 'Environment profile in model ZIP'
        sql = {Path(n).stem: archive.read(n).decode('utf-8-sig') for n in names if 'models' in Path(n).parts[:-1] and n.endswith('.sql')}
        aliases = set(sql)
        for text in sql.values():
            aliases.update(re.findall(r'\balias\s*=\s*[\'\"]([a-zA-Z0-9_]+)[\'\"]', text))
            refs = re.findall(r'\bref\(\s*[\'\"]([^\'\"]+)[\'\"]\s*\)', text)
            assert not set(refs) - set(sql), 'Missing ref(): ' + str(set(refs) - set(sql))
        manifests = [n for n in names if tuple(Path(n).parts[-2:]) == ('target', 'manifest.json')]
        if manifests:
            nodes = json.loads(archive.read(manifests[0])).get('nodes', {}).values()
            models = [n for n in nodes if n.get('resource_type') == 'model']
            assert len(models) == len(sql), 'Manifest/model count mismatch'
            aliases.update(n['alias'] for n in models)
        else:
            tables = [n for n in names if n.endswith('/models.tsv')]
            assert len(tables) == 1, 'Legacy import inventory missing'
            rows = list(csv.DictReader(io.StringIO(archive.read(tables[0]).decode('utf-8-sig')), delimiter='\t'))
            assert len(rows) == len(sql), 'TSV/model count mismatch'
            root = tables[0][:-len('models.tsv')]
            for row in rows:
                assert root + row['sql_path'] in names, 'TSV SQL missing: ' + row['name']
                if row.get('alias'):
                    aliases.add(row['alias'])
        return len(sql), aliases


def check(root, origins=False):
    index = json.loads((root / '06-delivery/content-index.json').read_text())
    # Screens copied from 06patch (sync_screens_from_06patch.py): byte-for-byte copies that keep its schema version.
    record = root / '06-delivery/provenance/screens-from-06patch.json'
    synced = json.loads(record.read_text())['files'] if record.is_file() else {}
    for path, entry in synced.items():
        assert sha((root / path).read_bytes()) == entry['sha256'], 'Screen edited here instead of in 06patch: ' + path
    repo = Path(subprocess.check_output(['git', '-C', str(root), 'rev-parse', '--show-toplevel'], universal_newlines=True).strip())
    counts = {'files': len(index['files']), 'workbooks': 0, 'fixtureRows': 0, 'screens': 0, 'sqlBindings': 0}
    for item in index['files']:
        file = root / item['path']
        assert file.is_file() and sha(file.read_bytes()) == item['sha256'], 'Changed/missing: ' + item['path']
        origin = item.get('origin')
        if origins and origin:
            data = subprocess.check_output(['git', '-C', str(repo), 'show', origin['commit'] + ':' + origin['path']])
            if origin.get('entry'):
                data = zipfile.ZipFile(io.BytesIO(data)).read(origin['entry'])
            assert sha(data) == origin['sha256'], 'Changed origin: ' + item['path']
    summary = {}
    for domain, spec in index['domains'].items():
        n, aliases = model_info(root / spec['modelPackage'])
        assert n == spec['sqlModels'], 'Unexpected model count: ' + domain
        fixture_rows = {}
        for name in spec['excel']:
            rows = xlsx_rows(root / name)
            csv_path = root / spec.get('excelCsv', {}).get(name, str(Path(name).with_suffix('.csv')))
            csv_rows = list(csv.reader(csv_path.open(encoding='utf-8-sig', newline='')))
            mapping = spec.get('excelColumnMappings', {}).get(Path(name).stem)
            if mapping:
                assert rows[0] == mapping['excel'] and csv_rows[0] == mapping['ods'], 'Header mapping mismatch: ' + name
                reserved = [csv_rows[0].index(c) for c in mapping.get('csvReservedEmpty', [])]
                assert all(row[i] == '' for row in csv_rows[1:] for i in reserved), 'Reserved CSV column not empty: ' + name
                values = [[v for i, v in enumerate(row) if i not in reserved] for row in csv_rows[1:]]
                assert rows[1:] == values, 'Excel/CSV values mismatch: ' + name
            else:
                assert rows == csv_rows, 'Excel/CSV mismatch: ' + name
            fixture_rows[Path(name).stem] = len(rows) - 1
        assert sum(fixture_rows.values()) == spec['fixtureRows'], 'Unexpected fixture count: ' + domain
        queries = 0
        for screen in spec['screens']:
            config = json.loads((root / screen['path']).read_text())
            expected = synced[screen['path']]['schemaVersion'] if screen['path'] in synced else index['screenSchemaVersion']
            assert config['schemaVersion'] == expected, 'Wrong screen version: ' + screen['path']
            ids = [c['id'] for c in config['components']]
            assert len(ids) == len(set(ids)), 'Duplicate component ID'
            for comp in config['components']:
                source = comp.get('dataSource') or {}
                sql = source.get('sqlConfig') or {}
                if not sql.get('query'):
                    continue
                queries += 1
                assert sql.get('databaseId') == '{{DATABASE_ID}}', 'Site database ID in portable screen'
                relations = set(re.findall(r'\b(biz_[a-zA-Z0-9_]+)\b', sql['query']))
                assert not relations - aliases, 'Unknown model relation in ' + screen['path'] + ': ' + str(relations - aliases)
        summary[domain] = {'sqlModels': n, 'excel': len(spec['excel']), 'fixtureRows': fixture_rows, 'screens': len(spec['screens']), 'sqlBindings': queries}
        counts['workbooks'] += len(spec['excel'])
        counts['fixtureRows'] += sum(fixture_rows.values())
        counts['screens'] += len(spec['screens'])
        counts['sqlBindings'] += queries
    return {'version': index['version'], 'status': 'PASS', 'scope': 'file hashes, committed origins, ZIP CRC/ref closure, Excel/CSV equality, screen version/model relations; no runtime or browser claims', 'counts': counts, 'domains': summary}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--origins', action='store_true')
    args = parser.parse_args()
    print(json.dumps(check(ASSETS, args.origins), ensure_ascii=False, indent=2))
