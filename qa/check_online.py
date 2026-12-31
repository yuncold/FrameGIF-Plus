"""Exercise the bundled extractor and the real yt-dlp download path on synthetic local inputs, offline."""
import io
import http.server
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
KERNEL = ROOT / 'app/build/generated/online/assets/yt-dlp.zip'
WORKER = ROOT / 'app/src/main/assets/links.py'
FFMPEG = os.getenv('FFMPEG', 'ffmpeg')
FFPROBE = os.getenv('FFPROBE', 'ffprobe')


def ff(*args):
    subprocess.run([FFMPEG, '-nostdin', '-v', 'error', *args], timeout=30, check=True)


def check_proxy():
    tunnels = []

    class TestProxy(http.server.BaseHTTPRequestHandler):
        status = 502

        def do_CONNECT(self):
            tunnels.append(self.path)
            self.send_error(self.status)

        def log_message(self, *args):
            pass

    with http.server.HTTPServer(('127.0.0.1', 0), TestProxy) as server:
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            address = f'http://127.0.0.1:{server.server_port}'
            request = f'https://fixture.invalid/sample.mp4\n{address}\n'.encode()
            result = subprocess.run([sys.executable, '-IB', WORKER, KERNEL, 'unused', 'preview'],
                                    capture_output=True, input=request, timeout=30)
            assert result.returncode == 1 and json.loads(result.stdout)['event'] == 'error'
            assert len(tunnels) >= 2 and set(tunnels) == {'fixture.invalid:443'}, tunnels
            TestProxy.status = 407
            denied = subprocess.run([sys.executable, '-IB', WORKER, KERNEL, 'unused', 'preview'],
                                    capture_output=True, input=request, timeout=30)
            assert denied.returncode == 1 and json.loads(denied.stdout)['reason'] == 'proxy_auth', denied.stdout
            invalid = subprocess.run([sys.executable, '-IB', WORKER, KERNEL, 'unused', 'preview'],
                                     capture_output=True, input=b'https://fixture.invalid/\nhttp://bad:0\n', timeout=10)
            assert invalid.returncode == 1 and json.loads(invalid.stdout)['reason'] == 'proxy'
        finally:
            server.shutdown()
            worker.join()
    print('PASS direct probe and yt-dlp both used the test HTTP proxy, invalid proxy and HTTP 407 handled')


def local_download(env, port, timeout):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def fixture(url, proxy, **headers):
        request = urllib.request.Request(f'http://127.0.0.1:{port}/media', headers=headers)
        return opener.open(request, timeout=timeout)

    with patch.dict(env, open_url=fixture, send=lambda **event: None):
        env['transfer_direct']('https://fixture.invalid/media', {'size': 0})


def check_resume(env):
    content = bytes(range(256)) * (32 * 4096)
    calls = []
    started, release = threading.Event(), threading.Event()

    class SlowMedia(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            requested = self.headers.get('Range')
            calls.append((requested, self.headers.get('If-Range')))
            offset = int(requested[6:-1]) if requested else 0
            self.send_response(206 if offset else 200)
            self.send_header('ETag', '"fixture"')
            self.send_header('Content-Length', str(len(content) - offset))
            if offset:
                self.send_header('Content-Range', f'bytes {offset}-{len(content) - 1}/{len(content)}')
            self.end_headers()
            if len(calls) <= 2:
                for pos in range(offset, offset + 1024 * 1024, 65536):
                    self.wfile.write(content[pos:pos + 65536])
                    time.sleep(.01)
                started.set()
                release.wait(timeout=8)
            else:
                self.wfile.write(content[offset:])

        def log_message(self, *args):
            pass

    part, video = Path('video.part'), Path('video')
    with http.server.ThreadingHTTPServer(('127.0.0.1', 0), SlowMedia) as server:
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            program = ('import runpy,sys; qa=runpy.run_path(sys.argv[1]); '
                       'env=runpy.run_path(str(qa["WORKER"]))["run"].__globals__; '
                       'qa["local_download"](env, int(sys.argv[2]), 10)')
            with subprocess.Popen([sys.executable, '-IB', '-c', program, str(Path(__file__).resolve()),
                                   str(server.server_port)]) as child:
                try:
                    assert started.wait(timeout=6) and child.poll() is None
                finally:
                    child.kill()
                    child.wait(timeout=5)
            first = part.stat().st_size
            assert not video.exists() and 0 < first < len(content)
            try:
                local_download(env, server.server_port, .5)
                raise AssertionError('Expected a stalled socket to time out')
            except TimeoutError:
                pass
            second = part.stat().st_size
            assert first < second < len(content) and not video.exists()
            release.set()
            local_download(env, server.server_port, 10)
            assert calls == [(None, None), (f'bytes={first}-', '"fixture"'), (f'bytes={second}-', '"fixture"')], calls
            assert video.read_bytes() == content and not part.exists() and not Path('resume.json').exists()
            video.unlink()
        finally:
            release.set()
            server.shutdown()
            worker.join()
    print('PASS 32 MiB slow HTTP, worker killed, socket timed out, byte-exact resume at', first, 'and', second)


def check_restart(env, response_type):
    url = 'https://fixture.invalid/media'
    for mode in ('etag', 'resource', 'range', 'ignored', 'weak', 'missing', '416'):
        calls = []

        def fetch(address, **headers):
            calls.append(headers.get('Range'))
            if len(calls) == 1:
                tag = {'weak': 'W/"one"', 'missing': ''}.get(mode, '"one"')
                return response_type(io.BytesIO(b'old'), url, {'Content-Length': '8', 'ETag': tag})
            if calls[-1] and mode == '416':
                raise urllib.error.HTTPError(url, 416, 'Requested Range Not Satisfiable', {}, None)
            if calls[-1] and mode != 'ignored':
                return response_type(io.BytesIO(b'bytes'), url + ('2' if mode == 'resource' else ''),
                                     {'Content-Length': '5', 'ETag': '"two"' if mode == 'etag' else '"one"',
                                      'Content-Range': 'bytes 2-6/8' if mode == 'range' else 'bytes 3-7/8'}, status=206)
            return response_type(io.BytesIO(b'newbytes'), url, {'Content-Length': '8', 'ETag': '"two"'})

        with patch.dict(env, open_url=fetch):
            try:
                env['transfer_direct'](url, {'size': 8})
                raise AssertionError('Truncated file accepted')
            except env['Failure'] as error:
                assert str(error) == 'interrupted'
            env['transfer_direct'](url, {'size': 8})
            assert Path('video').read_bytes() == b'newbytes', mode
            expect = [None, None] if mode in ('weak', 'missing') else [None, 'bytes=3-']
            if mode not in ('ignored', 'weak', 'missing'):
                expect.append(None)
            assert calls == expect, (mode, calls)
            Path('video').unlink()
    print('PASS safe restart on changed resource, invalid range, ignored Range, weak/missing validators and HTTP 416')


def main():
    check_proxy()
    check = subprocess.run([sys.executable, '-IB', WORKER, KERNEL, 'unused', 'check'],
                           capture_output=True, input=b'\n', check=True, timeout=30)
    assert json.loads(check.stdout) == {'event': 'version', 'version': '2026.12.12'}
    sys.path.insert(0, str(KERNEL))
    from yt_dlp import YoutubeDL
    from yt_dlp.networking.common import Response
    run = runpy.run_path(str(WORKER))['run']
    env = run.__globals__
    for address in ('198.18.0.1', '198.19.255.254', '::ffff:198.18.0.1'):
        ip = env['numeric_ip'](address)
        assert env['permitted'](ip, resolved=True) and not env['permitted'](ip)
    for address in ('127.0.0.1', '10.1.1.1', '169.254.169.254', '192.168.1.1', '::1', 'fe80::1'):
        assert not env['permitted'](env['numeric_ip'](address), resolved=True)
    for url in ('https://localhost/', 'https://[::1]/', 'https://192.168.1.1/', 'https://127.0.0.1/',
                'https://198.18.0.2/', 'https://[::ffff:198.19.0.2]/'):
        try:
            env['checked'](url)
            raise AssertionError('Private media destination was accepted')
        except env['Failure'] as problem:
            assert str(problem) == 'link'
    events = []
    env['send'] = lambda **event: events.append(event)
    check_resume(env)
    check_restart(env, Response)
    ff('-f', 'lavfi', '-i', 'testsrc2=size=192x108:rate=12', '-t', '2', '-c:v', 'libx264', '-movflags', '+faststart', 'input.mp4')
    ff('-f', 'lavfi', '-i', 'sine=frequency=500:sample_rate=44100', '-t', '2', '-c:a', 'aac', 'input.m4a')
    ff('-i', 'input.mp4', '-vf', 'fps=8,scale=128:-1', 'input.gif')
    payload = {ext: Path('input.' + ext).read_bytes() for ext in ('mp4', 'm4a', 'gif')}
    def response(ext, extra=0):
        return Response(io.BytesIO(payload[ext]), 'https://cdn.example.org/' + ext,
                        {'Content-Length': str(len(payload[ext]) + extra)})
    proxy = 'http://127.0.0.1:7890'
    for ext in ('mp4', 'gif'):
        def proxied(*args, **kwargs):
            assert kwargs['proxy'] == proxy
            return response(ext)
        env['open_url'] = proxied
        for action in ('preview', 'download'):
            run(action, 'https://cdn.example.org/wrong.png', 'unused', proxy)
            assert events[-1]['ext'] == ext
            if action == 'preview' and ext == 'mp4':
                assert events[-1]['duration'] == 2 and events[-1]['width'] == 192 and events[-1]['height'] == 108
        assert Path('video').read_bytes() == payload[ext]
        Path('video').unlink()
    env['open_url'] = lambda *a, **kw: response('mp4', extra=1)
    try:
        env['transfer_direct']('https://cdn.example.org/wrong.png', {'size': 0})
        raise AssertionError('Expected a truncated download to fail')
    except env['Failure'] as err:
        assert str(err) == 'interrupted'
    assert not Path('video').exists()
    Path('video.part').unlink()
    assert env['media_type'](b'<!doctype html>') is None
    def extractor(self, *args, **kwargs):
        assert self.params['proxy'] == proxy
        return self.process_ie_result(dict(
            id='test', title='synthetic', duration=2, extractor='fixture', extractor_key='Fixture',
            webpage_url='https://x.com/fixture', formats=[
                dict(url='https://cdn.example.org/m4a', acodec='mp4a.40.2', vcodec='none', ext='m4a', format_id='A'),
                dict(url='https://cdn.example.org/mp4', vcodec='avc1', acodec='none', ext='mp4', format_id='V',
                     width=192, height=108),
            ]), download=False)
    offset = len(payload['mp4']) // 3
    resumed = []
    def fetch(self, request):
        assert self.params['proxy'] == proxy
        url = getattr(request, 'url', request)
        assert url.startswith('https://cdn.example.org/')
        if url.endswith('/mp4'):
            resumed.append(request.headers.get('Range'))
            total = len(payload['mp4'])
            return Response(io.BytesIO(payload['mp4'][offset:]), url,
                            {'Content-Length': str(total - offset),
                             'Content-Range': f'bytes {offset}-{total - 1}/{total}'}, status=206)
        return response(url.split('/')[-1])
    Path('video.part').write_bytes(payload['mp4'][:offset])
    with patch.object(YoutubeDL, 'extract_info', extractor), patch.object(YoutubeDL, 'urlopen', fetch):
        for action in ('preview', 'download'):
            run(action, 'https://x.com/fixture', 'unused', proxy)
            assert events[-1]['separate']
    assert resumed == [f'bytes={offset}-'], resumed
    assert Path('video').read_bytes() == payload['mp4'] and Path('audio').read_bytes() == payload['m4a']
    assert any(e.get('event') == 'progress' for e in events)
    opts = ['-protocol_whitelist', 'file', '-format_whitelist', 'mov,mp4,m4a,3gp,3g2,mj2']
    ff(*opts, '-i', 'video', *opts, '-i', 'audio', '-map', '0:V:0', '-map', '1:a:0', '-c', 'copy',
       '-movflags', '+faststart', 'remux.mp4')
    metadata = subprocess.check_output([FFPROBE, '-v', 'error', '-show_entries', 'stream=codec_type',
                                        '-of', 'json', 'remux.mp4'], timeout=20)
    assert [s['codec_type'] for s in json.loads(metadata)['streams']] == ['video', 'audio']
    ff('-i', 'remux.mp4', '-t', '1', '-vf', 'fps=8,scale=160:-1', 'result.gif')
    assert Path('result.gif').read_bytes().startswith(b'GIF8')
    print('PASS kernel, MP4/GIF sniffing, incomplete transfer, yt-dlp track selection and download, remux with audio and GIF export')


if __name__ == '__main__':
    cache = ROOT / '.cache/qa'
    cache.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=cache) as tmp:
        try:
            os.chdir(tmp)
            main()
        finally:
            os.chdir(ROOT)
