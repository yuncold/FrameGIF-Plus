"""Offline exercise of the production worker with transient TLS certs and loopback proxies."""
import base64
import contextlib
import http.client
import http.server
import json
import os
from pathlib import Path
import runpy
import secrets
import select
import socket
import socketserver
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse

ROOT = Path(__file__).resolve().parents[1]
WORKER = ROOT / 'app/src/main/assets/links.py'
KERNEL = ROOT / 'app/build/generated/online/assets/yt-dlp.zip'
DATA = b'GIF89a\x10\x00\x10\x00' + bytes(range(256)) * 1024


def fetch():
    sys.path.insert(0, str(KERNEL))
    from yt_dlp import YoutubeDL
    env = runpy.run_path(str(WORKER))
    url, proxy = sys.stdin.read().splitlines()
    env['public_only'](proxy)
    with env['proxy_transport'](proxy) as transport:
        with YoutubeDL(dict(quiet=True, proxy=transport, cachedir=False)) as ydl:
            with ydl.urlopen(url) as response:
                assert response.read() == DATA
        env['preview_cover'](url, transport)
        assert Path('cover').read_bytes() == DATA
        Path('cover').unlink()


class Origin(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.server.requests.append((self.path, self.headers))
        if self.path == '/generate_204':
            time.sleep(.045)
            self.send_response(204)
            self.end_headers()
            return
        if self.path == '/login':
            self.send_response(200)
            self.send_header('Content-Length', '0')
            self.end_headers()
            return
        if self.path == '/start':
            self.send_response(302)
            self.send_header('Location', '/clip.gif')
            self.end_headers()
            return
        partial = self.headers.get('Range') == 'bytes=0-32767'
        body = DATA[:32768] if partial else DATA
        self.send_response(206 if partial else 200)
        if partial:
            self.send_header('Content-Range', f'bytes 0-32767/{len(DATA)}')
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Content-Type', 'image/gif')
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass


class Proxy(socketserver.BaseRequestHandler):
    def negotiate(self, client):
        scheme, user, password = self.server.settings
        incoming = client.makefile('rb')

        def terminated():
            result = bytearray()
            while (byte := incoming.read(1)) != b'\0':
                assert byte and len(result) < 255
                result += byte
            return result

        if scheme.startswith('http'):
            assert incoming.readline().startswith(b'CONNECT fixture.invalid:443 ')
            headers = http.client.parse_headers(incoming)
            expected = 'Basic ' + base64.b64encode(user + b':' + password).decode() if user else None
            if headers.get('Proxy-Authorization') != expected:
                client.sendall(b'HTTP/1.1 407 Proxy Authentication Required\r\n\r\n')
                return False
            client.sendall(b'HTTP/1.1 200 Connection established\r\n\r\n')
        elif scheme.startswith('socks4'):
            assert incoming.read(4) == b'\4\1\1\xbb'
            target = incoming.read(4)
            assert terminated() == user
            if scheme == 'socks4a':
                assert target[:3] == bytes(3) and terminated() == b'fixture.invalid'
            else:
                assert target == socket.inet_aton('93.184.216.34')
            client.sendall(b'\0\x5a' + bytes(6))
        else:
            assert incoming.read(1) == b'\5'
            methods = incoming.read(incoming.read(1)[0])
            if user:
                if 2 not in methods:
                    client.sendall(b'\5\xff')
                    return False
                client.sendall(b'\5\2')
                assert incoming.read(1) == b'\1'
                assert incoming.read(incoming.read(1)[0]) == user
                if incoming.read(incoming.read(1)[0]) != password:
                    client.sendall(b'\1\1')
                    return False
                client.sendall(b'\1\0')
            else:
                assert 0 in methods
                client.sendall(b'\5\0')
            assert incoming.read(3) == b'\5\1\0'
            if scheme == 'socks5h':
                assert incoming.read(1) == b'\3'
                assert incoming.read(incoming.read(1)[0]) == b'fixture.invalid'
            else:
                assert incoming.read(5) == b'\1' + socket.inet_aton('93.184.216.34')
            assert incoming.read(2) == b'\1\xbb'
            client.sendall(b'\5\0\0\1' + bytes(6))
        incoming.close()
        return True

    def handle(self):
        self.request.settimeout(10)
        client = self.request
        try:
            if self.server.settings[0] == 'https':
                client = self.server.tls.wrap_socket(client, server_side=True)
            if not self.negotiate(client):
                return
            with socket.create_connection(self.server.origin, timeout=10) as origin:
                while True:
                    ready = [client] if isinstance(client, ssl.SSLSocket) and client.pending() else (
                        select.select([client, origin], [], [], 10)[0])
                    if not ready:
                        raise TimeoutError()
                    for source in ready:
                        block = source.recv(65536)
                        if not block:
                            return
                        (client if source is origin else origin).sendall(block)
        except (ConnectionError, ssl.SSLError):
            pass
        finally:
            client.close()


@contextlib.contextmanager
def serving(server):
    with server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield server
        finally:
            server.shutdown()
            thread.join()


def test():
    cert = str(Path('fixture.crt').resolve())
    subprocess.run([os.getenv('OPENSSL', 'openssl'), 'req', '-x509', '-newkey', 'rsa:2048', '-nodes',
                    '-keyout', 'fixture.key', '-out', cert, '-days', '1', '-subj', '/CN=fixture.invalid',
                    '-addext', 'subjectAltName=DNS:fixture.invalid,IP:93.184.216.34,IP:127.0.0.1'],
                   check=True, timeout=20, stderr=subprocess.PIPE)
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(cert, 'fixture.key')
    user = '测试+name'.encode()
    password = (secrets.token_hex(12) + '@:/+% #').encode()
    media = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Origin)
    media.socket = tls.wrap_socket(media.socket, server_side=True)
    with serving(media) as origin, \
            serving(socketserver.ThreadingTCPServer(('127.0.0.1', 0), Proxy)) as proxy:
        proxy.tls, proxy.origin = tls, origin.server_address

        def request(action, address, trusted=True, path='/start'):
            env = {k: v for k, v in os.environ.items() if not k.lower().endswith('_proxy')}
            if trusted:
                env['SSL_CERT_FILE'] = cert
            args = [__file__, 'fetch'] if action == 'fetch' else [WORKER, KERNEL, 'unused', action]
            result = subprocess.run([sys.executable, '-IBS', *args], capture_output=True, env=env, timeout=40,
                                    input=f'https://{host}{path}\n{address}\n'.encode())
            assert password[:24] not in result.stdout + result.stderr
            if result.returncode:
                assert not result.stderr, result.stderr[-500:]
                return json.loads(result.stdout)['reason']
            if action == 'probe':
                data = json.loads(result.stdout)
                assert data['event'] == 'probe' and 40 <= data['latencyMs'] <= 15000
                assert set(data) == {'event', 'latencyMs'}
            return 'ok'

        for scheme in ('http', 'https', 'socks4', 'socks4a', 'socks5', 'socks5h'):
            host = '93.184.216.34' if scheme in ('socks4', 'socks5') else 'fixture.invalid'
            origin.requests = []
            target = f'127.0.0.1:{proxy.server_address[1]}'
            proxy.settings = scheme, b'', b''
            bare = f'{scheme}://{target}'
            assert request('probe', bare, path='/generate_204') == 'ok'
            assert request('probe', '', path='/generate_204') == 'proxy'
            assert request('fetch', bare) == 'ok', scheme
            proxy.settings = scheme, user, password
            info = urllib.parse.quote(user, safe='')
            if not scheme.startswith('socks4'):
                info += ':' + urllib.parse.quote(password, safe='')
            address = f'{scheme}://{info}@{target}'
            assert request('probe', address, path='/generate_204') == 'ok'
            assert request('probe', address) == 'probe_response'
            assert request('probe', address, path='/login') == 'probe_response'
            assert not any(Path(name).exists() for name in ('video', 'plan.json', 'cover'))
            for action in ('fetch', 'preview', 'download'):
                result = request(action, address)
                assert result == 'ok', (scheme, action, result)
            assert len(origin.requests) == 16, (scheme, len(origin.requests))
            for _, headers in origin.requests:
                assert not headers.get('Proxy-Authorization') and not headers.get('Ytdl-socks-proxy')
                assert password[:24] not in bytes(headers)
            assert Path('video').read_bytes() == DATA
            assert password[:24] not in Path('plan.json').read_bytes()
            for name in ('cover', 'video', 'plan.json'):
                Path(name).unlink()
            if not scheme.startswith('socks4'):
                assert request('probe', address.replace(password[:24].decode(), 'wrong'),
                               path='/generate_204') == 'proxy_auth'
                assert request('preview', bare) == 'proxy_auth'
                denied = request('preview', address.replace(password[:24].decode(), 'wrong'))
                assert denied == 'proxy_auth', (scheme, denied)
            if scheme == 'https':
                assert request('probe', address, trusted=False, path='/generate_204') == 'proxy_tls'
                assert request('preview', address, trusted=False) == 'proxy_tls'
            assert len(origin.requests) == 16
            print('PASS', scheme, 'probe latency, anonymous, authenticated, TLS redirect, yt-dlp, cover and download',
                  flush=True)


if __name__ == '__main__':
    if sys.argv[1:] == ['fetch']:
        fetch()
    else:
        cache = ROOT / '.cache/qa'
        cache.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=cache) as tmp:
            try:
                os.chdir(tmp)
                test()
            finally:
                os.chdir(ROOT)
