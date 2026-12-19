#!/usr/bin/env python3
"""서버 이전 점검: 주요 기능을 차례로 호출해 통과 · 실패를 표로 보여 준다.

사용: python3 infra/oci/smoke.py https://api-oci.peakpic.app
  - 게스트 2명 로그인 → 내 정보 → 시그널링(WebSocket) 세션 만들기 · 참여
  - 함께 채우기: 만들기 → 사진 올리기 → 받은 주소로 다시 내려받기(저장소 · 서명 주소) → 지우기
  - 카탈로그(프레임 · 배너 · 포즈) 목록
  - 포즈 데이터(앱이 peakpic.app/pose 에서 직접 받는 것): 버전 목록 · 목록 · 매칭 데이터 · 그림 한 장
만든 데이터는 끝에 스스로 지운다. 사람에게 알림이 가는 기능(문의 · B2B 문의)은 부르지 않는다.
토큰 · 주소의 서명 값은 출력하지 않는다. 필요: Python 3.9+, websockets, Pillow.
"""
import asyncio, io, json, sys, time, urllib.error, urllib.request, uuid

BASE = (sys.argv[1] if len(sys.argv) > 1 else 'https://api-oci.peakpic.app').rstrip('/')
RUN = uuid.uuid4().hex[:8]
results = []


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


opener = urllib.request.build_opener(NoRedirect)


def call(method, path, token=None, body=None, ctype='application/json', absolute=False):
    url = path if absolute else BASE + path
    data = body if isinstance(body, (bytes, type(None))) else json.dumps(body).encode()
    req = urllib.request.Request(url, data=data, method=method)
    # 기본 User-Agent(Python-urllib)는 Cloudflare 가 막는 일이 있어 앱처럼 보이게 한다
    req.add_header('User-Agent', 'peakpic-smoke/1.0')
    if data is not None:
        req.add_header('Content-Type', ctype)
    if token:
        req.add_header('Authorization', 'Bearer ' + token)
    started = time.time()
    try:
        with opener.open(req, timeout=20) as res:
            status, headers, raw = res.status, res.headers, res.read()
    except urllib.error.HTTPError as e:
        status, headers, raw = e.code, e.headers, e.read()
    ms = int((time.time() - started) * 1000)
    try:
        parsed = json.loads(raw) if raw and 'json' in (headers.get('Content-Type') or '') else None
    except ValueError:
        parsed = None
    return status, headers, raw, parsed, ms


def record(name, ok, detail=''):
    results.append((name, ok, detail))
    print(('  통과  ' if ok else '  실패  ') + name + (f'  — {detail}' if detail else ''), flush=True)
    return ok


def find_strings(value, needle):
    if isinstance(value, dict):
        for v in value.values():
            yield from find_strings(v, needle)
    elif isinstance(value, list):
        for v in value:
            yield from find_strings(v, needle)
    elif isinstance(value, str) and needle in value:
        yield value


def jpeg_bytes():
    from PIL import Image, ImageDraw
    im = Image.new('RGB', (600, 800), (244, 81, 30))
    ImageDraw.Draw(im).rectangle((60, 80, 540, 720), outline=(255, 255, 255), width=12)
    buf = io.BytesIO()
    im.save(buf, 'JPEG', quality=85)
    return buf.getvalue()


def guest(role):
    status, _, _, body, ms = call('POST', '/auth/guest', body={'deviceId': f'smoke-{RUN}-{role}'})
    token = (body or {}).get('accessToken')
    record(f'게스트 로그인({role})', status == 200 and bool(token), f'{status} · {ms}ms')
    return token


async def signaling(owner, participant):
    import websockets
    ws_url = BASE.replace('http', 'ws', 1) + '/signaling'

    async def wait_for(sock, wanted, seconds=10):
        end = time.time() + seconds
        seen = []
        while time.time() < end:
            try:
                msg = json.loads(await asyncio.wait_for(sock.recv(), timeout=end - time.time()))
            except (asyncio.TimeoutError, ValueError):
                break
            seen.append(msg.get('type'))
            if msg.get('type') in wanted:
                return msg, seen
        return None, seen

    try:
        async with websockets.connect(f'{ws_url}?token={owner}', open_timeout=10) as a:
            record('시그널링 WebSocket 연결(디렉터)', True)
            await a.send(json.dumps({'type': 'CREATE_SESSION'}))
            created, seen = await wait_for(a, {'SESSION_CREATED'})
            code = (created or {}).get('sessionCode')
            if not record('촬영 세션 만들기', bool(code), '' if code else f'받은 메시지 {seen}'):
                return
            async with websockets.connect(f'{ws_url}?token={participant}', open_timeout=10) as b:
                await b.send(json.dumps({'type': 'JOIN_SESSION', 'sessionCode': code}))
                joined, seen = await wait_for(a, {'PEER_JOINED'})
                record('촬영자 참여 → 디렉터에게 알림(PEER_JOINED)', bool(joined), '' if joined else f'받은 메시지 {seen}')
    except Exception as e:  # noqa: BLE001 — 점검 도구라 어떤 실패든 표에 남긴다
        record('시그널링 WebSocket', False, type(e).__name__ + ': ' + str(e)[:120])


def fill_together(token):
    status, _, raw, body, ms = call('POST', '/fills', token, {'frame': 'Black', 'layout': 'Grid', 'title': f'smoke {RUN}'})
    code = (body or {}).get('code')
    if not record('함께 채우기 만들기', status == 201 and bool(code), f'{status} · {ms}ms' + ('' if code else ' · ' + raw[:120].decode(errors='replace'))):
        return
    try:
        photo = jpeg_bytes()
        status, _, raw, body, ms = call('PUT', f'/fills/{code}/slots/0?name=smoke', token, photo, 'image/jpeg')
        if not record('사진 올리기(저장소 쓰기)', status == 200, f'{status} · {ms}ms · {len(photo) // 1024}KB' + ('' if status == 200 else ' · ' + raw[:160].decode(errors='replace'))):
            return
        status, _, _, body, ms = call('GET', f'/fills/{code}', token)
        urls = list(find_strings(body, '/images/'))
        if not record('세션 다시 읽기 → 사진 주소', status == 200 and bool(urls), f'{status} · 주소 {len(urls)}개'):
            return
        url = urls[0]
        host = url.split('/')[2] if url.startswith('http') else BASE.split('/')[2]
        if host != BASE.split('/')[2]:
            # 서버가 돌려준 주소가 다른 서버를 가리킨다(예: 리허설인데 운영 주소). 설정 문제라 실패로 적는다
            record('사진 주소의 호스트', False, f'{host} — 점검 대상과 다름(public-base-url 설정 확인)')
            url = BASE + '/' + url.split('/', 3)[3]
        status, headers, raw, _, ms = call('GET', url, token, absolute=url.startswith('http'))
        via = 'API 가 바로 응답'
        if status in (301, 302, 303, 307):
            # 저장소 서명 주소로 넘긴다. 서명 값은 출력하지 않고 호스트만 적는다
            target = headers.get('Location', '')
            via = '서명 주소 → ' + target.split('/')[2] if '//' in target else '서명 주소'
            status, _, raw, _, ms = call('GET', target, absolute=True)
        record('사진 내려받기(저장소 읽기)', status == 200 and len(raw) > 1000, f'{status} · {len(raw) // 1024}KB · {via}')
    finally:
        status, _, _, _, _ = call('DELETE', f'/fills/{code}', token)
        record('만든 세션 지우기', status in (200, 204), str(status))


POSE_BASE = 'https://peakpic.app/pose/assets'   # 앱이 직접 받는 포즈 데이터(API 를 거치지 않는다). 자세한 대조는 pose-assets-check.py


def pose_assets():
    """앱이 서버를 거치지 않고 받는 포즈 데이터가 열리는지: 버전 목록 → 최신 버전의 목록 · 매칭 데이터 → 그림 한 장.
    2026-12 에 저장소를 옮기며 이 주소가 사라졌는데 API 점검만 있어서 나흘 뒤 문의로 알았다."""
    status, _, _, versions, ms = call('GET', POSE_BASE + '/versions.json', absolute=True)
    if not record('포즈 데이터 버전 목록', status == 200 and isinstance(versions, list) and bool(versions), f'{status} · {ms}ms · {versions if status == 200 else ""}'):
        return
    v = versions[-1]
    status, _, _, meta, ms = call('GET', f'{POSE_BASE}/{v}/meta.json', absolute=True)
    shots = [s for p in (meta or {}).get('poses', []) for s in p.get('shots', [])]
    if not record('포즈 목록(meta.json)', status == 200 and bool(shots), f'{status} · {ms}ms · {v} · 샷 {len(shots)}개'):
        return
    n = meta['num_vectors']
    status, _, raw, _, _ = call('GET', f'{POSE_BASE}/{v}/index.bin', absolute=True)
    record('포즈 매칭 데이터(index.bin) 크기', status == 200 and len(raw) == n * 14 * 2 * 2, f'{status} · {len(raw):,}바이트 · 기대 {n * 56:,}')
    shot = shots[0]
    status, headers, raw, _, _ = call('GET', f'{POSE_BASE}/{shot.get("src") or v}/thumb/{shot["shot"]}.jpg', absolute=True)
    record('포즈 그림 한 장(thumb)', status == 200 and len(raw) > 1000 and 'image' in (headers.get('Content-Type') or ''), f'{status} · {len(raw) // 1024}KB')


def main():
    print(f'대상: {BASE}\n')
    status, _, _, body, ms = call('GET', '/actuator/health/readiness')
    record('서버 준비 상태', status == 200 and (body or {}).get('status') == 'UP', f'{status} · {ms}ms')
    owner, participant = guest('owner'), guest('participant')
    if owner:
        status, _, _, _, ms = call('GET', '/auth/me', owner)
        record('내 정보(토큰 인증)', status == 200, f'{status} · {ms}ms')
    if owner and participant:
        asyncio.run(signaling(owner, participant))
    if owner:
        fill_together(owner)
        for name, path in [('카탈로그 프레임', '/catalog/frames'), ('카탈로그 배너', '/catalog/banners'), ('카탈로그 포즈', '/catalog/pose')]:
            status, _, raw, body, ms = call('GET', path, owner)
            count = len(body) if isinstance(body, list) else len(next((v for v in (body or {}).values() if isinstance(v, list)), [])) if isinstance(body, dict) else 0
            record(name, status == 200, f'{status} · {ms}ms · 항목 {count}개')
    pose_assets()
    failed = [r for r in results if not r[1]]
    print(f'\n결과: {len(results) - len(failed)}개 통과 · {len(failed)}개 실패 (총 {len(results)}개)')
    sys.exit(1 if failed else 0)


if __name__ == '__main__':
    main()
