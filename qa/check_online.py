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
        def do_CONNECT(self):
            tunnels.append(self.path)
            self.send_error(502)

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
            invalid = subprocess.run([sys.executable, '-IB', WORKER, KERNEL, 'unused', 'preview'],
                                     capture_output=True, input=b'https://fixture.invalid/\nhttp://bad:0\n', timeout=10)
            assert invalid.returncode == 1 and json.loads(invalid.stdout)['reason'] == 'proxy'
        finally:
            server.shutdown()
            worker.join()
    print('PASS direct probe and yt-dlp both used the test HTTP proxy, invalid proxy rejected')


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
    for url in ('https://localhost/', 'https://[::1]/', 'https://192.168.1.1/', 'https://127.0.0.1/'):
        try:
            env['checked'](url)
            raise AssertionError('Private media destination was accepted')
        except env['Failure'] as problem:
            assert str(problem) == 'link'
    events = []
    env['send'] = lambda **event: events.append(event)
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
    Path('video').unlink()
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
    def fetch(self, request):
        assert self.params['proxy'] == proxy
        url = getattr(request, 'url', request)
        assert url.startswith('https://cdn.example.org/')
        return response(url.split('/')[-1])
    with patch.object(YoutubeDL, 'extract_info', extractor), patch.object(YoutubeDL, 'urlopen', fetch):
        for action in ('preview', 'download'):
            run(action, 'https://x.com/fixture', 'unused', proxy)
            assert events[-1]['separate']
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
