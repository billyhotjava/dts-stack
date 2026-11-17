#!/usr/bin/env python3
"""Validate test assets only; never calls a DTS service or modifies a database."""

import csv
import hashlib
import http.client
import importlib.util
import json
import re
import threading
import time
import xml.etree.ElementTree as ET
import zipfile
from decimal import Decimal
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parent
NS = {'m': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}


def rows(name):
    with (ROOT / 'files' / name).open(encoding='utf-8', newline='') as source:
        return list(csv.DictReader(source))


def total(records, key='amount'):
    return sum((Decimal(row[key]) for row in records), Decimal(0))


def workbook_cells(path):
    with zipfile.ZipFile(path) as archive:
        assert archive.testzip() is None, path
        strings = []
        if 'xl/sharedStrings.xml' in archive.namelist():
            strings = [''.join(node.itertext()) for node in ET.fromstring(archive.read('xl/sharedStrings.xml'))]
        metadata = ET.fromstring(archive.read('xl/workbook.xml'))
        relationships = ET.fromstring(archive.read('xl/_rels/workbook.xml.rels'))
        targets = {node.attrib['Id']: node.attrib['Target'] for node in relationships}
        result = {}
        for sheet in metadata.find('m:sheets', NS):
            relation = sheet.attrib['{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id']
            target = targets[relation]
            member = target.lstrip('/') if target.startswith('/') else 'xl/' + target
            tree = ET.fromstring(archive.read(member))
            cells = {}
            for cell in tree.findall('.//m:sheetData/m:row/m:c', NS):
                kind = cell.attrib.get('t', 'n')
                value = cell.find('m:v', NS)
                formula = cell.find('m:f', NS)
                assert kind != 'e', (path, sheet.attrib['name'], cell.attrib['r'])
                if kind == 's':
                    parsed = strings[int(value.text)]
                elif kind == 'inlineStr':
                    inline = cell.find('m:is', NS)
                    parsed = ''.join(inline.itertext()) if inline is not None else None
                elif value is None or value.text is None:
                    parsed = None
                elif kind in {'str', 'd'}:
                    parsed = value.text
                else:
                    parsed = Decimal(value.text)
                cells[cell.attrib['r']] = (parsed, formula.text if formula is not None else None)
            result[sheet.attrib['name']] = cells
        return result


def validate():
    expected = json.loads((ROOT / 'expected.json').read_text())
    checks = []
    case_ids = []
    for document in sorted(ROOT.parent.glob('0[1-5]-*.md')):
        ids = re.findall(r'^## (S109-[A-Z0-9]+-\d{2})\b', document.read_text(), re.M)
        case_ids.extend(ids)
        for block in re.split(r'^## S109-', document.read_text(), flags=re.M)[1:]:
            assert '追溯：' in block and '预期：' in block and '证据：' in block, document
            assert '1. ' in block and '2. ' in block and '3. ' in block, document
    assert len(case_ids) == len(set(case_ids)) == 52, case_ids
    for document in ROOT.parent.rglob('*.md'):
        for target in re.findall(r'\]\(([^)]+)\)', document.read_text()):
            parsed = urlsplit(target)
            if not parsed.scheme and parsed.path:
                assert (document.parent / unquote(parsed.path)).exists(), (document, target)
    checks.append('52 unique detailed case IDs and all relative Markdown links')
    for name, control in [('period-2026-10-v1.csv', 'oct_v1'), ('period-2026-10-v2.csv', 'oct_v2'),
                          ('period-2026-10-v3.csv', 'oct_v3'), ('period-2026-11.csv', 'nov'), ('other-task.csv', 'other_task')]:
        data = rows(name)
        reference = expected['periods'][control]
        assert len(data) == reference['rows'] and total(data) == Decimal(reference['amount']), name
        assert {r['item_code']: Decimal(r['amount']) for r in data} == {k: Decimal(v) for k, v in reference['items'].items()}
    assert total(rows('period-2026-10-v1.csv')) + total(rows('append-2026-10.csv')) == Decimal('42')
    assert list(rows('empty.csv')) == []
    controls = expected['periods']
    assert Decimal(controls['oct_v1']['amount']) + Decimal(controls['nov']['amount']) + Decimal(controls['other_task']['amount']) == Decimal(controls['all_before']['amount'])
    assert Decimal(controls['oct_v2']['amount']) + Decimal(controls['nov']['amount']) + Decimal(controls['other_task']['amount']) == Decimal(controls['scope_v2']['amount'])
    assert Decimal(controls['oct_v3']['amount']) + Decimal(controls['nov']['amount']) + Decimal(controls['other_task']['amount']) == Decimal(controls['scope_v3']['amount'])
    assert Decimal(controls['oct_v2']['amount']) + Decimal(controls['other_task']['amount']) == Decimal(controls['replace_task_v2']['amount'])
    checks.append('period snapshots, append and empty source controls')
    clean = expected['cleaning']
    assert len(rows('cleaning-good.csv')) == clean['goodRows'] == 5
    assert len(rows('cleaning-mixed.csv')) == clean['mixedRows'] == 9
    assert sum((Decimal(r['amount']) for r in clean['rows'] if r['amount'] is not None), Decimal(0)) == Decimal('13195.00')
    assert {r['source_row_id'] for r in rows('cleaning-mixed.csv')} - {r['source_row_id'] for r in rows('cleaning-good.csv')} == set(clean['badRowReasons'])
    checks.append('cleaning row identities, NULL/zero and independent Decimal control')
    dedup = rows('dedup-input.csv')
    retained = [r for r in dedup if r['source_row_id'] in expected['dedup']['retained']]
    assert len(dedup) == 6 and len(retained) == 3 and total(retained) == Decimal('64')
    # Independent business selection using explicit tuple ordering, not the DTS SQL compiler.
    picked = {}
    for row in dedup:
        priority = (bool(row['updated_at']), row['updated_at'], int(row['sequence']))
        current = picked.get(row['item_code'])
        if current is None or priority > current[0]:
            picked[row['item_code']] = (priority, row['source_row_id'])
    assert sorted(value[1] for value in picked.values()) == expected['dedup']['retained']
    checks.append('dedup retained identities and amount')
    step_rows = rows('step-order.csv')
    filtered = [r for r in step_rows if Decimal(r['amount']) < 50]
    assert len(filtered) == 2 and total(filtered) == Decimal('30')
    newest = {key: max((r for r in step_rows if r['item_code'] == key), key=lambda r: r['updated_at']) for key in {'A', 'B'}}
    assert all(Decimal(r['amount']) >= 50 for r in newest.values())
    assert len(rows('dim-code.csv')) == 2 and len(rows('dim-code-duplicate.csv')) == 3
    checks.append('noncommuting step order and duplicate dimension fixtures')
    specs = json.loads((ROOT / 'workbooks.json').read_text())
    sheet_count = 0
    for spec in specs:
        actual = workbook_cells(ROOT / 'files' / spec['file'])
        assert list(actual) == [sheet['name'] for sheet in spec['sheets']], spec['file']
        for sheet in spec['sheets']:
            sheet_count += 1
            cells = actual[sheet['name']]
            for row_index, row in enumerate([sheet['headers'], *sheet['rows']], 1):
                for col_index, value in enumerate(row):
                    address = chr(65 + col_index) + str(row_index)
                    cell_value, formula = cells.get(address, (None, None))
                    if address in sheet.get('formulas', {}):
                        assert formula == sheet['formulas'][address].lstrip('='), (spec['file'], address)
                        assert cell_value == Decimal('30'), (spec['file'], address, cell_value)
                    elif isinstance(value, (int, float)):
                        assert cell_value == Decimal(str(value)) and formula is None, (spec['file'], address)
                    else:
                        assert cell_value == value and formula is None, (spec['file'], address, value, cell_value)
            assert all(int(re.search(r'\d+$', address)[0]) <= len(sheet['rows']) + 1 or value[0] is None
                       for address, value in cells.items()), spec['file']
        csv_path = ROOT / 'files' / spec['file'].replace('.xlsx', '.csv')
        if len(spec['sheets']) == 1 and csv_path.exists():
            sheet = spec['sheets'][0]
            csv_rows = rows(csv_path.name)
            assert csv_rows == [{key: '' if value is None else str(value) for key, value in zip(sheet['headers'], row)} for row in sheet['rows']], spec['file']
    assert len(specs) == 11 and sheet_count == 12
    checks.append('11 XLSX / 12 sheets: raw types, rows, CSV equality, no extra data, formula text and cache=30')
    module_spec = importlib.util.spec_from_file_location('s109_api_fixture', ROOT / 'api' / 'serve.py')
    module = importlib.util.module_from_spec(module_spec)
    module_spec.loader.exec_module(module)
    server = module.ThreadingHTTPServer(('127.0.0.1', 0), module.Handler)
    server.slow_seconds = 0.02
    worker = threading.Thread(target=server.serve_forever, daemon=True)
    worker.start()

    def request(path):
        connection = http.client.HTTPConnection('127.0.0.1', server.server_port, timeout=2)
        try:
            connection.request('GET', path)
            response = connection.getresponse()
            return response.status, response.read()
        finally:
            connection.close()

    try:
        for mode, amount in [('normal', '15'), ('corrected', '20')]:
            items = []
            for page in range(1, 4):
                status, body = request(f'/{mode}?page={page}')
                payload = json.loads(body)['data']
                assert status == 200 and payload['total'] == 5 and payload['page'] == page
                items.extend(payload['items'])
            assert len(items) == 5 and len({r['id'] for r in items}) == 5 and total(items) == Decimal(amount)
        assert request('/fail-page-2?page=2')[0] == 503
        assert request('/denied?page=1')[0] == 401
        assert json.loads(request('/empty?page=1')[1])['data']['total'] == 0
        assert json.loads(request('/normal?page=4')[1])['data']['items'] == []
        assert request('/bad-json?page=1')[1] == b'{invalid fixture json'
        assert request('/normal?page=0')[0] == 400 and request('/normal?page=101')[0] == 400
        assert request('/../expected.json')[0] == 404
        start = time.monotonic()
        assert request('/slow-page-2?page=2')[0] == 200 and time.monotonic() - start >= 0.02
    finally:
        server.shutdown()
        server.server_close()
        worker.join(timeout=2)
    checks.append('local synthetic HTTP: 3 pages, correction, 503/401/invalid/empty/delay and bounded paths')
    manifest = json.loads((ROOT / 'manifest.json').read_text())
    for name, control in manifest['files'].items():
        content = (ROOT / name).read_bytes()
        assert len(content) == control['bytes'] and hashlib.sha256(content).hexdigest() == control['sha256'], name
    actual_paths = {str(path.relative_to(ROOT)) for path in ROOT.rglob('*')
                    if path.is_file() and path.name != 'manifest.json' and '__pycache__' not in path.parts}
    assert actual_paths == set(manifest['files']), actual_paths ^ set(manifest['files'])
    checks.append('all data files match SHA256 manifest')
    return {'assetValidation': 'PASS', 'productCases': 'NOT_RUN', 'caseCount': 52,
            'xlsxCount': len(specs), 'sheetCount': sheet_count, 'checks': checks,
            'notExecuted': ['DTS APIs', 'deployment', 'real feature cases', 'capacity/Chrome95/customer acceptance']}


if __name__ == '__main__':
    print(json.dumps(validate(), ensure_ascii=False, indent=2))
