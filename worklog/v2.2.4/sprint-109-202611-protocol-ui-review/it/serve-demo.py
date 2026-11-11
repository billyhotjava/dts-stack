"""Serve the static review on loopback; no product service or backend is started."""
from pathlib import Path
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
from functools import partial
import argparse

parser = argparse.ArgumentParser(description='DTS static review server (loopback only)')
parser.add_argument('--port', type=int, default=8765)
args = parser.parse_args()
feature = Path(__file__).resolve().parent.parent / 'features' / 'F1-协议差距界面补齐与评审'
handler = partial(SimpleHTTPRequestHandler, directory=str(feature))
server = ThreadingHTTPServer(('127.0.0.1', args.port), handler)
print('Static review: http://127.0.0.1:%d/demo/index.html' % args.port, flush=True)
try:
    server.serve_forever()
finally:
    server.server_close()
