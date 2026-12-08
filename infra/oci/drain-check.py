"""배포 중 연결 보호 점검: 세션 N개(소켓 2N개)를 붙여 둔 채 배포를 돌리고, 닫힘 코드 · 재접속 · 재접속 뒤 중계를 본다.
사용: python3 infra/oci/drain-check.py [세션 수] [지켜볼 초] [주소]   → 그동안 VM 에서 ./deploy.sh <지금 태그>
기대: 닫힘 코드 1012(서버 재시작 예고) → 바로 재접속 성공 → 상대에게 PEER_RECONNECTED → 중계 정상."""
import asyncio, json, sys, time, uuid, urllib.request, collections
import websockets
N = int(sys.argv[1]) if len(sys.argv) > 1 else 6
WATCH = int(sys.argv[2]) if len(sys.argv) > 2 else 420
BASE = (sys.argv[3] if len(sys.argv) > 3 else 'https://api.peakpic.app').rstrip('/'); WS = BASE.replace('http', 'ws', 1) + '/signaling'
T0 = time.time(); stats = collections.Counter(); events = []
def log(msg): events.append(f'[{time.time() - T0:5.0f}초] {msg}'); print(events[-1], flush=True)
def guest(tag):
    req = urllib.request.Request(BASE + '/auth/guest', data=json.dumps({'deviceId': f'smoke-drain-{tag}-{uuid.uuid4().hex[:8]}'}).encode(), method='POST',
                                 headers={'Content-Type': 'application/json', 'User-Agent': 'peakpic-smoke/1.0'})
    return json.load(urllib.request.urlopen(req, timeout=20))['accessToken']

class Peer:
    def __init__(self, name, token): self.name, self.token, self.sock, self.inbox, self.code = name, token, None, asyncio.Queue(), None
    async def connect(self, first=None):
        self.sock = await websockets.connect(f'{WS}?token={self.token}', open_timeout=10)
        await self.sock.send(json.dumps(first or {'type': 'JOIN_SESSION', 'sessionCode': self.code}))
    async def run(self):
        while time.time() - T0 < WATCH + 30:
            try:
                async for raw in self.sock:
                    m = json.loads(raw); await self.inbox.put(m)
                    if m.get('type') == 'PEER_RECONNECTED': stats['상대 재접속 알림'] += 1
            except websockets.ConnectionClosed as e:
                code = e.rcvd.code if e.rcvd else 'abnormal'
                stats[f'닫힘 코드 {code}'] += 1; log(f'{self.name} 닫힘 (코드 {code})')
            if time.time() - T0 >= WATCH: return
            t = time.time()
            for attempt in range(20):
                try: await self.connect(); break
                except Exception: await asyncio.sleep(0.5)
            else:
                stats['재접속 실패'] += 1; log(f'{self.name} 재접속 실패'); return
            stats['재접속 성공'] += 1; log(f'{self.name} 재접속 ({time.time() - t:.1f}초, 시도 {attempt + 1}회)')
    async def ping_loop(self):
        while time.time() - T0 < WATCH:
            await asyncio.sleep(20)
            try: await self.sock.send(json.dumps({'type': 'PING'}))
            except Exception: pass

async def relay_ok(a, b, tag):
    for q in (a.inbox, b.inbox):
        while not q.empty(): q.get_nowait()
    try:
        await a.sock.send(json.dumps({'type': 'OFFER', 'sdp': tag}))
        end = time.time() + 8
        while time.time() < end:
            m = await asyncio.wait_for(b.inbox.get(), timeout=end - time.time())
            if m.get('type') == 'OFFER': return True
    except Exception: pass
    return False

async def main():
    pairs = []
    for i in range(N):
        a, b = Peer(f'세션{i} 디렉터', guest('a')), Peer(f'세션{i} 촬영자', guest('b'))
        await a.connect({'type': 'CREATE_SESSION'})
        code = json.loads(await a.sock.recv())['sessionCode']; a.code = b.code = code
        await b.connect()
        pairs.append((a, b))
    tasks = [asyncio.create_task(f()) for a, b in pairs for f in (a.run, b.run, a.ping_loop, b.ping_loop)]
    await asyncio.sleep(2)
    print(f'세션 {N}개 연결됨. 시작 전 중계:', sum([await relay_ok(a, b, 'before') for a, b in pairs]), f'/ {N}  — 이제 배포를 돌리세요', flush=True)
    await asyncio.sleep(WATCH)
    ok = sum([await relay_ok(a, b, 'after') for a, b in pairs])
    print(f'\n결과: 배포 뒤 중계 {ok} / {N}')
    for k, v in sorted(stats.items()): print(f'  {k}: {v}')
    for a, b in pairs:
        try: await a.sock.send(json.dumps({'type': 'END_SESSION', 'sessionCode': a.code}))
        except Exception: pass
    for t in tasks: t.cancel()
asyncio.run(main())
