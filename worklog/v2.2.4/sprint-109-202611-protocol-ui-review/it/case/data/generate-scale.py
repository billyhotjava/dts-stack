#!/usr/bin/env python3
"""Opt-in synthetic CSV capacity data; no product or database access."""

import argparse
import csv
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rows', type=int, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if not 1 <= args.rows <= 10_000_000:
        parser.error('rows must be 1..10000000; choose the approved scale explicitly')
    with args.output.open('x', encoding='utf-8', newline='') as output:
        writer = csv.writer(output, lineterminator='\n')
        writer.writerow(['item_code', 'org_code', 'period', 'amount', 'source_row_id'])
        for number in range(1, args.rows + 1):
            writer.writerow([f'I{number:010d}', 'ORG_A', '2026-10', '1.00', f'SCALE-{number}'])
    print(f'{args.rows} rows; exact total CNY {args.rows}.00; output {args.output}')


if __name__ == '__main__':
    main()
