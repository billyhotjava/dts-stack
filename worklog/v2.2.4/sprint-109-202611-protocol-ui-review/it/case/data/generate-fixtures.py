#!/usr/bin/env python3
"""Generate synthetic text fixtures only. Never connects to DTS or a database."""

import csv
import hashlib
import io
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def write_json(relative, value):
    target = ROOT / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def write_csv(relative, headers, rows):
    stream = io.StringIO(newline='')
    writer = csv.writer(stream, lineterminator='\n')
    writer.writerow(headers)
    writer.writerows(rows)
    target = ROOT / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(stream.getvalue(), encoding='utf-8')


def main():
    headers = ['item_code', 'org_code', 'period', 'amount', 'source_row_id']
    datasets = {
        'period-2026-10-v1': [['A', 'ORG_A', '2026-10', 10, 'OCT-A'], ['B', 'ORG_A', '2026-10', 20, 'OCT-B']],
        'period-2026-10-v2': [['A', 'ORG_A', '2026-10', 10, 'OCT-A'], ['B', 'ORG_A', '2026-10', 25, 'OCT-B']],
        'period-2026-10-v3': [['A', 'ORG_A', '2026-10', 10, 'OCT-A']],
        'period-2026-11': [['C', 'ORG_A', '2026-11', 40, 'NOV-C'], ['D', 'ORG_A', '2026-11', 50, 'NOV-D']],
        'other-task': [['Z', 'ORG_B', '2026-10', 99, 'OTHER-Z']],
        'append-2026-10': [['E', 'ORG_A', '2026-10', 5, 'APP-E'], ['F', 'ORG_A', '2026-10', 7, 'APP-F']],
        'empty': [],
    }
    books = []
    for name, rows in datasets.items():
        write_csv(f'files/{name}.csv', headers, rows)
        books.append({'file': f'{name}.xlsx', 'sheets': [{'name': 'Data', 'headers': headers, 'rows': rows}]})
    books.append({'file': 'multi-sheet.xlsx', 'sheets': [
        {'name': '2026-10', 'headers': headers, 'rows': datasets['period-2026-10-v1']},
        {'name': '2026-11', 'headers': headers, 'rows': datasets['period-2026-11']},
    ]})
    clean_headers = ['item_code', 'amount_text', 'date_text', 'category_text', 'source_row_id']
    good = [
        ['000123', '1,200.50', '2026/10/01', ' A ', 'C01'],
        ['000124', '1.2万元', '2026-10-02', 'B', 'C02'],
        ['000125', None, '2026-10-03', 'A', 'C03'],
        ['000126', '0', '2026-10-04', 'A', 'C04'],
        ['000127', '-5.50', '2026-10-05', 'B', 'C05'],
    ]
    bad = [
        ['000128', '待定', '2026-10-06', 'A', 'C06'],
        ['000129', '25', '2026-02-30', 'A', 'C07'],
        ['000130', '999999999999999999999.99', '2026-10-08', 'A', 'C08'],
        ['000131', '10', '01/02/2026', 'X', 'C09'],
    ]
    for name, rows in [('cleaning-good', good), ('cleaning-mixed', good + bad)]:
        write_csv(f'files/{name}.csv', clean_headers, rows)
        books.append({'file': name + '.xlsx', 'sheets': [{'name': 'Raw', 'headers': clean_headers, 'rows': rows}]})
    books.append({'file': 'formula-input.xlsx', 'sheets': [{
        'name': 'Data', 'headers': ['item_code', 'org_code', 'period', 'amount', 'part_a', 'part_b', 'source_row_id'],
        'rows': [['FORMULA', 'ORG_A', '2026-10', None, 10, 20, 'FORMULA-1']],
        'formulas': {'D2': '=SUM(E2:F2)'},
    }]})
    write_json('workbooks.json', books)
    write_csv('files/invalid-structure.csv', ['org_code', 'period'], [['ORG_A', '2026-10']])
    write_csv('files/dim-code.csv', ['category_code', 'category_name'], [['A', '标准类别甲'], ['B', '标准类别乙']])
    write_csv('files/dim-code-duplicate.csv', ['category_code', 'category_name'], [['A', '标准类别甲'], ['A', '冲突类别甲'], ['B', '标准类别乙']])
    dedup = [
        ['A', 10, '2026-10-01T00:00:00Z', 1, 'D01'],
        ['A', 12, '2026-10-02T00:00:00Z', 2, 'D02'],
        ['A', 13, '2026-10-02T00:00:00Z', 3, 'D03'],
        ['B', 20, None, 1, 'D04'],
        ['B', 21, '2026-10-01T00:00:00Z', 2, 'D05'],
        ['C', 30, None, 1, 'D06'],
    ]
    write_csv('files/dedup-input.csv', ['item_code', 'amount', 'updated_at', 'sequence', 'source_row_id'], dedup)
    write_csv('files/step-order.csv', ['item_code', 'amount', 'updated_at', 'source_row_id'], [
        ['A', 10, '2026-10-01T00:00:00Z', 'S01'], ['A', 100, '2026-10-02T00:00:00Z', 'S02'],
        ['B', 20, '2026-10-01T00:00:00Z', 'S03'], ['B', 200, '2026-10-02T00:00:00Z', 'S04'],
    ])
    write_json('coverage-contract.json', {
        'fixtureOnly': True, 'unit': {'org_code': 'ORG_A', 'period': '2026-10'},
        'timezone': 'Asia/Shanghai', 'validCompleteSnapshot': {'coverage': 'RANGE', 'complete': True},
        'unknownSnapshot': {'coverage': 'UNSPECIFIED', 'complete': None},
        'rule': 'Only an explicitly complete ORG_A/2026-10 snapshot may replace missing rows in that scope. Not an API payload.',
    })
    write_json('model-variants.json', {
        'fixtureOnly': True, 'notAnApiPayload': True,
        'r1': {'fields': {'item_code': 'text', 'org_code': 'text', 'period': 'text', 'amount': 'numeric(18,2)', 'source_row_id': 'text'}, 'amountFactor': 1},
        'r2_nullable': {'change': 'add memo text nullable', 'amountFactor': 1},
        'r2_processing': {'change': 'explicit amount * 2 processing implementation', 'amountFactor': 2},
        'r3_breaking': {'change': 'rename amount to amount_text; requires an explicit migration plan'},
        'note': 'These are independent case variants, not a ready-to-submit model JSON. Use current UI and actual revision/checksum.',
    })
    write_json('fact-scenarios.json', {
        'fixtureOnly': True, 'notAnApiPayload': True,
        'scenarios': [
            {'name': 'latest_failed_previous_committed', 'latestAttempt': {'alias': 'B19', 'state': 'FAILED'}, 'lastCommittedBatch': {'alias': 'B18', 'rows': 2, 'amount': '30.00'}, 'readState': 'OK'},
            {'name': 'committed_empty', 'latestAttempt': {'alias': 'B20', 'state': 'SUCCEEDED'}, 'lastCommittedBatch': {'alias': 'B20', 'rows': 0, 'amount': '0.00'}, 'readState': 'OK', 'coverage': 'explicit_complete_test_scope'},
            {'name': 'unavailable', 'readState': 'UNAVAILABLE', 'lastCommittedBatch': 'must not replace persisted success with invented empty success'},
            {'name': 'unknown_coverage', 'readState': 'OK', 'coverage': 'UNSPECIFIED', 'canAssumeNovember': False},
            {'name': 'wrong_environment_or_target', 'readState': 'OK', 'targetMatch': False, 'mayWrite': False},
        ],
    })
    write_json('expected.json', {
        'source': 'Hand-specified synthetic business controls, independent of DTS/compiler implementation.',
        'moneyUnit': 'CNY', 'moneyComparison': 'Decimal exact; NULL amount excluded from SUM and counted separately',
        'periods': {
            'oct_v1': {'rows': 2, 'items': {'A': '10.00', 'B': '20.00'}, 'amount': '30.00'},
            'oct_v2': {'rows': 2, 'items': {'A': '10.00', 'B': '25.00'}, 'amount': '35.00'},
            'oct_v3': {'rows': 1, 'items': {'A': '10.00'}, 'amount': '10.00'},
            'nov': {'rows': 2, 'items': {'C': '40.00', 'D': '50.00'}, 'amount': '90.00'},
            'other_task': {'rows': 1, 'items': {'Z': '99.00'}, 'amount': '99.00'},
            'all_before': {'rows': 5, 'amount': '219.00'},
            'scope_v2': {'rows': 5, 'amount': '224.00'}, 'scope_v3': {'rows': 4, 'amount': '199.00'},
            'replace_task_v2': {'rows': 3, 'amount': '134.00'}, 'append_to_oct_v1': {'rows': 4, 'amount': '42.00'},
            'model_two_periods_v1_v2_v3': ['120.00', '125.00', '100.00'],
        },
        'cleaning': {'goodRows': 5, 'nonNullAmounts': 4, 'amount': '13195.00', 'mixedRows': 9, 'badRows': 4,
            'rows': [
                {'source_row_id': 'C01', 'item_code': '000123', 'amount': '1200.50', 'date': '2026-10-01', 'category_code': 'A'},
                {'source_row_id': 'C02', 'item_code': '000124', 'amount': '12000.00', 'date': '2026-10-02', 'category_code': 'B'},
                {'source_row_id': 'C03', 'item_code': '000125', 'amount': None, 'date': '2026-10-03', 'category_code': 'A'},
                {'source_row_id': 'C04', 'item_code': '000126', 'amount': '0.00', 'date': '2026-10-04', 'category_code': 'A'},
                {'source_row_id': 'C05', 'item_code': '000127', 'amount': '-5.50', 'date': '2026-10-05', 'category_code': 'B'},
            ], 'badRowReasons': {'C06': ['unknown_amount'], 'C07': ['invalid_calendar_date'], 'C08': ['numeric_18_2_overflow'], 'C09': ['ambiguous_date', 'unknown_category']},
        },
        'dedup': {'inputRows': 6, 'outputRows': 3, 'amount': '64.00', 'retained': ['D03', 'D05', 'D06']},
        'stepOrder': {'filterThenDedup': {'rows': 2, 'amount': '30.00'}, 'dedupThenFilter': {'rows': 0, 'amount': '0.00'}},
        'union': {'all': {'rows': 4, 'amount': '60.00'}, 'distinct': {'rows': 2, 'amount': '30.00'}},
        'database': {'baseIds': [1, 2], 'baseAmount': '30.00', 'afterLateIds': [1, 2, 3, 4], 'afterLateAmount': '42.00', 'afterFutureIds': [1, 2, 3, 4, 5], 'afterFutureAmount': '47.00', 'octoberShanghaiBoundaryIds': [101], 'octoberShanghaiAmount': '1.00'},
        'api': {'pages': 3, 'rows': 5, 'normalAmount': '15.00', 'correctedAmount': '20.00', 'failedAttemptKeeps': '15.00', 'emptyRows': 0},
        'formula': {'cell': 'Data!D2', 'formula': 'SUM(E2:F2)', 'cachedValue': 30},
    })
    for version in ['normal', 'corrected']:
        items = [{'id': f'A{i}', 'org_code': 'ORG_A', 'period': '2026-10', 'amount': 10 if version == 'corrected' and i == 5 else i} for i in range(1, 6)]
        for page in range(1, 4):
            write_json(f'api/{version}-page-{page}.json', {'data': {'items': items[(page - 1) * 2:page * 2], 'total': 5, 'page': page, 'pageSize': 2}})
    write_json('api/empty-page-1.json', {'data': {'items': [], 'total': 0, 'page': 1, 'pageSize': 2}})
    manifest = {'version': 's109-f2-f3-cases-v1', 'syntheticOnly': True, 'files': {}}
    for path in sorted(ROOT.rglob('*')):
        if path.is_file() and path.name != 'manifest.json' and '__pycache__' not in path.parts:
            payload = path.read_bytes()
            manifest['files'][str(path.relative_to(ROOT))] = {'bytes': len(payload), 'sha256': hashlib.sha256(payload).hexdigest()}
    write_json('manifest.json', manifest)
    print(f'Generated text fixtures; manifest contains {len(manifest["files"])} files. No product API/DB called.')


if __name__ == '__main__':
    main()
