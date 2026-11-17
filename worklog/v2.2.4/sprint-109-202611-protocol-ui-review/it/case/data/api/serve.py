#!/usr/bin/env python3
"""Bounded synthetic HTTP source. Not a DTS connector or a production service."""

import argparse
import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

ROOT = Path(__file__).resolve().parent


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        parsed = urlsplit(self.path)
        scenario = parsed.path.strip('/')
        options = {'normal', 'corrected', 'fail-page-2', 'slow-page-2', 'empty', 'bad-json', 'denied'}
        if scenario not in options:
            self.respond(404, b'{"error":"unknown scenario"}')
            return
        raw = parse_qs(parsed.query).get('page', ['1'])
        if len(raw) != 1 or not raw[0].isascii() or not raw[0].isdigit() or len(raw[0]) > 3:
            self.respond(400, b'{"error":"invalid page"}')
            return
        page = int(raw[0])
        if page < 1 or page > 100:
            self.respond(400, b'{"error":"page outside fixture bound"}')
            return
        if scenario == 'denied':
            self.respond(401, b'{"error":"fixture denied"}')
            return
        if scenario == 'bad-json':
            self.respond(200, b'{invalid fixture json')
            return
        if scenario == 'fail-page-2' and page == 2:
            self.respond(503, b'{"error":"fixture page 2 failure"}')
            return
        if scenario == 'slow-page-2' and page == 2:
            time.sleep(self.server.slow_seconds)
        version = 'corrected' if scenario in {'corrected', 'fail-page-2'} else 'normal'
        if scenario == 'empty' or page > 3:
            payload = {'data': {'items': [], 'total': 0 if scenario == 'empty' else 5, 'page': page, 'pageSize': 2}}
            self.respond(200, json.dumps(payload).encode())
            return
        self.respond(200, (ROOT / f'{version}-page-{page}.json').read_bytes())

    def respond(self, code, body):
        self.send_response(code)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        # Log status/path only; fixture requests have no credentials or sensitive payloads.
        print(fmt % args, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', default='127.0.0.1')
    parser.add_argument('--port', type=int, default=18091)
    parser.add_argument('--slow-seconds', type=float, default=3)
    args = parser.parse_args()
    if not 0 < args.slow_seconds <= 30:
        parser.error('slow-seconds must be >0 and <=30')
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    server.slow_seconds = args.slow_seconds
    print(f'Synthetic API fixture at http://{args.host}:{server.server_port}; pageSize=2', flush=True)
    try:
        server.serve_forever()
    finally:
        server.server_close()


if __name__ == '__main__':
    main()
