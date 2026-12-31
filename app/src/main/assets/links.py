# SPDX-License-Identifier: GPL-3.0-only
"""Single-use Android worker. Private working directory, JSON over pipes, no shell or URL in argv."""
import contextlib
import hashlib
import ipaddress
import json
import os
import re
import socket
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path


class Failure(Exception):
    pass


def send(**data):
    print(json.dumps(data, ensure_ascii=True, allow_nan=False), file=sys.__stdout__, flush=True)


def numeric_ip(address):
    ip = ipaddress.ip_address(address)
    return getattr(ip, 'ipv4_mapped', None) or ip


# Clash/Mihomo can resolve public hostnames to these fake IPs through a system VPN/TUN,
# even with the app's HTTP proxy off. Allow them only at connect time, never as literal
# media URLs. An explicit proxy still restricts every connection to its own endpoints.
FAKE_IP_RANGE = ipaddress.ip_network('198.18.0.0/15')


def permitted(ip, *, resolved=False):
    if ip in FAKE_IP_RANGE:
        return resolved
    return not ip.is_multicast and ip.is_global


def proxy_addresses(proxy):
    if not proxy:
        return set()
    try:
        parts = urllib.parse.urlsplit(proxy)
        if (parts.scheme != 'http' or not parts.hostname or not parts.port or parts.username is not None
                or parts.path or parts.query or parts.fragment):
            raise Failure('proxy')
        addresses = socket.getaddrinfo(parts.hostname, parts.port, type=socket.SOCK_STREAM)
        if not addresses:
            raise Failure('proxy')
        return {(numeric_ip(addr[0]), addr[1]) for *_, addr in addresses}
    except (ValueError, OSError) as exc:
        raise Failure('proxy') from exc


def public_only(proxy=''):
    endpoints = proxy_addresses(proxy)
    # Check the actual numeric destination on each connection, including redirects and CDN requests.
    def guard(event, args):
        if event != 'socket.connect' or args[0].family not in (socket.AF_INET, socket.AF_INET6):
            return
        try:
            ip = numeric_ip(args[1][0])
        except ValueError as exc:
            raise PermissionError('numeric address required') from exc
        if endpoints:
            if (ip, args[1][1]) not in endpoints:
                raise PermissionError('proxy required')
        elif not permitted(ip, resolved=True):
            raise PermissionError('public links only')
    sys.addaudithook(guard)


def checked(url):
    p = urllib.parse.urlsplit(url)
    if p.scheme != 'https' or not p.hostname or p.username is not None or p.password is not None:
        raise Failure('link')
    host = p.hostname.rstrip('.')
    if host == 'localhost' or host.endswith(('.local', '.localhost')):
        raise Failure('link')
    with contextlib.suppress(ValueError):
        if not permitted(numeric_ip(host)):
            raise Failure('link')
    return p


class SecureRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        checked(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def open_url(url, timeout=16, proxy='', **headers):
    checked(url)
    req = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 '
                                             '(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36', **headers})
    handler = urllib.request.ProxyHandler({'https': proxy} if proxy else {})
    return urllib.request.build_opener(handler, SecureRedirect).open(req, timeout=timeout)


def media_type(data):
    if data[:6] in (b'GIF87a', b'GIF89a'):
        return 'gif'
    if data[4:8] in (b'ftyp', b'moov', b'mdat', b'wide', b'free'):
        return 'mov' if data[8:12] == b'qt  ' else 'mp4'
    if data[:4] == b'\x1aE\xdf\xa3':
        return 'webm' if b'webm' in data[:4096] else 'mkv'
    if data[:4] == b'RIFF' and data[8:12] == b'AVI ':
        return 'avi'
    if data[:3] == b'FLV':
        return 'flv'
    if data[:4] == b'OggS':
        return 'ogv'
    if data[:1] == b'G' and data[188:189] == b'G' and data[376:377] == b'G':
        return 'ts'


def movie_info(data):
    """Read only in-range ISO-BMFF header boxes. Missing fields stay unknown until the full probe."""
    def boxes(blob):
        offset = 0
        while offset + 8 <= len(blob):
            size = int.from_bytes(blob[offset:offset + 4], 'big')
            if size < 8:
                break
            yield blob[offset + 4:offset + 8], blob[offset + 8:offset + size]
            offset += size
    result = {}
    for kind, moov in boxes(data):
        if kind != b'moov':
            continue
        for tag, box in boxes(moov):
            if tag == b'mvhd' and len(box) >= 32:
                pos, width = (20, 8) if box[0] == 1 else (12, 4)
                scale = int.from_bytes(box[pos:pos + 4], 'big')
                ticks = int.from_bytes(box[pos + 4:pos + 4 + width], 'big')
                if scale and 0 < ticks < scale * 864000:
                    result['duration'] = ticks / scale
            if tag == b'trak':
                for name, track in boxes(box):
                    if name == b'tkhd' and len(track) in (84, 96):
                        w = int.from_bytes(track[-8:-6], 'big')
                        h = int.from_bytes(track[-4:-2], 'big')
                        if w and h:
                            result.update(width=w, height=h)
    return result


def direct(url, proxy=''):
    with open_url(url, proxy=proxy, Range='bytes=0-32767') as response:
        data = response.read(32768)
        ext = media_type(data)
        if not ext:
            return None
        length = response.headers.get('Content-Range', '').partition('/')[2]
        if not length and response.status == 200:
            length = response.headers.get('Content-Length', '')
        name = urllib.parse.unquote(checked(response.url).path.rsplit('/', 1)[-1])
        result = dict(title=name or ext.upper(), size=int(length) if length.isdecimal() else 0,
                      source='直链', ext=ext, direct=True)
        if ext == 'gif':
            result.update(width=int.from_bytes(data[6:8], 'little'), height=int.from_bytes(data[8:10], 'little'))
            Path('cover').write_bytes(data)
        elif ext in ('mp4', 'mov'):
            result.update(movie_info(data))
        return result


def preview_cover(url, proxy=''):
    if not url:
        return
    with contextlib.suppress(Exception), open_url(url, timeout=5, proxy=proxy) as response:
        image = response.read(1536 * 1024 + 1)
        if len(image) <= 1536 * 1024:
            Path('cover').write_bytes(image)


def extract(ydl, url):
    info = ydl.extract_info(url, download=False)
    if info and 'entries' in info:
        info = next((e for e in info['entries'] if e), None)
    if not info or info.get('is_live') or info.get('live_status') in ('is_upcoming', 'is_live'):
        raise Failure('live')
    streams = info.get('requested_formats') or [info]
    if len(streams) > 2 or streams[0].get('vcodec') == 'none' or streams[0].get('ext') in ('jpg', 'png', 'webp', 'jpeg'):
        raise Failure('format')
    tracks = []
    sizes = []
    for part in streams:
        checked(part.get('url') or '')
        if part.get('has_drm') or part.get('protocol') not in ('https', 'http_dash_segments', 'm3u8_native', 'm3u8'):
            raise Failure('format')
        track = ydl.sanitize_info(part)
        track.pop('cookies', None)
        for key in ('formats', 'subtitles', 'automatic_captions', 'thumbnails', 'comments', 'chapters', 'requested_downloads'):
            track.pop(key, None)
        tracks.append(track)
        sizes.append(part.get('filesize') or part.get('filesize_approx') or 0)
    video = streams[0]
    meta = dict(source=info.get('extractor_key') or 'yt-dlp', title=(info.get('title') or '视频')[:200],
                width=video.get('width') or 0, height=video.get('height') or 0, duration=info.get('duration') or 0,
                ext=video.get('ext') or '', size=sum(sizes) if all(sizes) else 0, separate=len(streams) == 2,
                silent=len(streams) == 1 and video.get('acodec') == 'none')
    return meta, tracks, info.get('thumbnail')


def report(pos, total=0, channel=0, tracks=1):
    now = time.monotonic()
    if now - getattr(report, 'last', 0) > .25:
        report.last = now
        send(event='progress', pos=pos, total=total, channel=channel, tracks=tracks)


def resume_point(part, marker):
    try:
        offset = part.stat().st_size
        total, tag, target = json.loads(marker.read_text(encoding='utf-8'))
        if 0 < offset < total and re.fullmatch(r'"[!#-~]*"', tag):
            return offset, total, tag, target
    except (OSError, ValueError, TypeError):
        pass
    return 0, 0, '', ''


def transfer_direct(url, meta, proxy=''):
    part, marker, video = Path('video.part'), Path('resume.json'), Path('video')
    if video.is_file():
        return
    offset, size, validator, target = resume_point(part, marker)
    while True:
        headers = {'Accept-Encoding': 'identity'}
        if offset:
            headers.update({'Range': f'bytes={offset}-', 'If-Range': validator})
        try:
            response = open_url(url, proxy=proxy, **headers)
        except urllib.error.HTTPError as error:
            if offset and error.code in (412, 416):
                error.close()
                offset = 0
                continue
            raise
        with response:
            tag = response.headers.get('ETag') or ''
            resource = hashlib.sha256(response.url.encode()).hexdigest()
            length = int(response.headers.get('Content-Length') or 0)
            if response.headers.get('Content-Encoding', 'identity').lower() != 'identity':
                raise Failure('interrupted')
            if offset and response.status == 206:
                expected = f'bytes {offset}-{size - 1}/{size}'
                if (tag != validator or resource != target or response.headers.get('Content-Range') != expected
                        or (length and length != size - offset)):
                    offset = 0
                    continue
                total = size
            elif response.status == 200:
                offset = 0
                total = length or meta['size'] or 0
            else:
                raise Failure('interrupted')
            if not offset:
                marker.unlink(missing_ok=True)
            with part.open('ab' if offset else 'wb') as out:
                if not offset and total and re.fullmatch(r'"[!#-~]*"', tag):
                    marker.write_text(json.dumps([total, tag, resource]), encoding='utf-8')
                report(offset, total)
                read = getattr(response, 'read1', response.read)
                while chunk := read(131072):
                    out.write(chunk)
                    report(out.tell(), total)
                if not out.tell() or (total and total != out.tell()):
                    raise Failure('interrupted')
            part.replace(video)
            marker.unlink(missing_ok=True)
            return


def run(action, url, qjs, proxy=''):
    from yt_dlp import YoutubeDL
    from yt_dlp.version import __version__
    from yt_dlp_ejs import version as ejs_version
    options = dict(quiet=True, no_warnings=True, noprogress=True, cachedir=False, proxy=proxy,
                   noplaylist=True, playlist_items='1', socket_timeout=16, retries=2, fragment_retries=2,
                   continuedl=True, nopart=False, skip_unavailable_fragments=False, fixup='never', hls_prefer_native=True,
                   js_runtimes={'quickjs': {'path': qjs}}, remote_components=set(),
                   format='bv[ext=mp4][vcodec^=avc1][height<=1080]+ba[ext=m4a]/'
                          'b[ext=mp4][height<=1080]/bv[ext=mp4]+ba[ext=m4a]/b/bv+ba/bv')
    with YoutubeDL(options) as ydl:
        if action == 'check':
            if not callable(ydl.dl) or not ejs_version:
                raise Failure('kernel')
            send(event='version', version=__version__)
            return
        host = checked(url).hostname
        plan = Path('plan.json')
        if action == 'preview':
            meta = None
            # Site extractors handle short links and cookies themselves. Probe unknown URLs by content.
            known = ('youtube.com', 'youtu.be', 'x.com', 'twitter.com', 't.co', 'bilibili.com', 'b23.tv',
                     'douyin.com', 'xiaohongshu.com', 'xhslink.com', 'tiktok.com', 'instagram.com')
            if not any(host == d or host.endswith('.' + d) for d in known):
                with contextlib.suppress(OSError, ValueError):
                    meta = direct(url, proxy)
            if meta:
                tracks = []
            else:
                meta, tracks, cover = extract(ydl, url)
                preview_cover(cover, proxy)
            plan.write_text(json.dumps([meta, tracks]), encoding='utf-8')
            send(event='preview', **meta)
            return
        meta, tracks = json.loads(plan.read_text(encoding='utf-8'))
        if meta.get('direct'):
            transfer_direct(url, meta, proxy)
        else:
            def hook(status):
                report(status.get('downloaded_bytes') or 0, status.get('total_bytes') or
                       status.get('total_bytes_estimate') or 0, index, len(tracks))
            ydl.add_progress_hook(hook)
            for index, track in enumerate(tracks):
                filename = ('video', 'audio')[index]
                if Path(filename).is_file():
                    continue
                ok, _ = ydl.dl(filename, track)
                if not ok:
                    raise Failure('interrupted')
        with open('video', 'rb') as source:
            ext = media_type(source.read(4096))
        if not ext:
            raise Failure('format')
        send(event='ready', ext=ext, separate=len(tracks) == 2)


def main():
    kernel, qjs, action = sys.argv[1:]
    sys.path.insert(0, kernel)
    url = sys.stdin.readline().strip()
    proxy = sys.stdin.readline().strip()
    for name in list(os.environ):
        if name.lower().endswith('_proxy'):
            del os.environ[name]
    try:
        public_only(proxy)
        with open(os.devnull, 'w') as null, contextlib.redirect_stdout(null), contextlib.redirect_stderr(null):
            run(action, url, qjs, proxy)
    except Exception as exc:
        message = str(exc).lower()
        reason = 'network'
        if isinstance(exc, Failure):
            reason = str(exc)
        elif isinstance(exc, ImportError):
            reason = 'kernel'
        elif 'no space' in message:
            reason = 'storage'
        elif proxy and ('407 proxy' in message or 'proxy authentication required' in message or
                        'tunnel connection failed: 407' in message):
            reason = 'proxy_auth'
        elif proxy and any(token in message for token in ('proxy', 'tunnel connection', 'refused', 'unreachable')):
            reason = 'proxy'
        elif any(t in message for t in ('login', 'sign in', 'cookies', '403', '429', 'private video', 'forbidden')):
            reason = 'restricted'
        elif 'unsupported url' in message or 'no video' in message or 'format is not available' in message:
            reason = 'format'
        send(event='error', reason=reason)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
