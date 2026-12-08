"""시그널링 점검: 세션 만들기 · 참여 · 양방향 중계 · 끊김 감지 · 재연결(촬영자 · 디렉터) · 종료 알림을 N회 되풀이한다.
사용: python3 infra/oci/ws-check.py [횟수] [주소]   필요: websockets"""
import asyncio, json, sys, time, uuid, urllib.request, collections
import websockets
BASE = (sys.argv[2] if len(sys.argv) > 2 else 'https://api-oci.peakpic.app').rstrip('/'); WS = BASE.replace('http', 'ws', 1) + '/signaling'
def guest(tag):
    req = urllib.request.Request(BASE + '/auth/guest', data=json.dumps({'deviceId': f'smoke-ws-{tag}-{uuid.uuid4().hex[:8]}'}).encode(), method='POST',
                                 headers={'Content-Type': 'application/json', 'User-Agent': 'peakpic-smoke/1.0'})
    return json.load(urllib.request.urlopen(req, timeout=20))['accessToken']
async def wait(sock, wanted, sec=8):
    end = time.time() + sec; seen = []
    while time.time() < end:
        try: m = json.loads(await asyncio.wait_for(sock.recv(), timeout=end - time.time()))
        except Exception: break
        seen.append(m.get('type') + (':' + str(m.get('message') or m.get('code') or '')[:40] if m.get('type') == 'ERROR' else ''))
        if m.get('type') in wanted: return m, seen
    return None, seen
tally = collections.Counter(); fails = []
def rec(name, ok, seen):
    tally[(name, bool(ok))] += 1
    if not ok: fails.append((name, seen))
async def round_(i):
    ta, tb = guest('a'), guest('b')
    a = await websockets.connect(f'{WS}?token={ta}'); await a.send(json.dumps({'type': 'CREATE_SESSION'}))
    m, s = await wait(a, {'SESSION_CREATED'}); code = m and m.get('sessionCode'); rec('1 세션 만들기', code, s)
    b = await websockets.connect(f'{WS}?token={tb}'); await b.send(json.dumps({'type': 'JOIN_SESSION', 'sessionCode': code}))
    m, s = await wait(a, {'PEER_JOINED'}); rec('2 참여 알림', m, s)
    await a.send(json.dumps({'type': 'OFFER', 'sdp': 'v=0 test'})); m, s = await wait(b, {'OFFER'}); rec('3 중계 디렉터→촬영자(OFFER)', m, s)
    await b.send(json.dumps({'type': 'ICE_CANDIDATE', 'candidate': 'candidate:test'})); m, s = await wait(a, {'ICE_CANDIDATE'}); rec('4 중계 촬영자→디렉터(ICE)', m, s)
    await a.send(json.dumps({'type': 'PING'})); m, s = await wait(a, {'PONG'}); rec('5 PING→PONG', m, s)
    # 촬영자 끊김 → 재연결
    b.transport.abort() if hasattr(b, 'transport') else await b.close()
    m, s = await wait(a, {'PEER_DISCONNECTED'}, 15); rec('6 촬영자 끊김 감지', m, s)
    b = await websockets.connect(f'{WS}?token={tb}'); await b.send(json.dumps({'type': 'JOIN_SESSION', 'sessionCode': code}))
    m, s = await wait(a, {'PEER_RECONNECTED', 'PEER_JOINED'}); rec('7 촬영자 재연결 알림', m, s + [m and m['type']])
    await a.send(json.dumps({'type': 'OFFER', 'sdp': 'v=0 again'})); m, s = await wait(b, {'OFFER'}); rec('8 재연결 뒤 중계', m, s)
    # 디렉터 끊김 → 재연결
    a.transport.abort() if hasattr(a, 'transport') else await a.close()
    m, s = await wait(b, {'PEER_DISCONNECTED'}, 15); rec('9 디렉터 끊김 감지', m, s)
    a = await websockets.connect(f'{WS}?token={ta}'); await a.send(json.dumps({'type': 'JOIN_SESSION', 'sessionCode': code}))
    m, s = await wait(a, {'SESSION_RESUMED', 'SESSION_CREATED'}); rec('10 디렉터 재연결(세션 복구)', m, s)
    m2, s2 = await wait(b, {'PEER_RECONNECTED', 'PEER_JOINED'}); rec('11 디렉터 재연결 알림', m2, s2)
    await b.send(json.dumps({'type': 'ICE_CANDIDATE', 'candidate': 'candidate:again'})); m, s = await wait(a, {'ICE_CANDIDATE'}); rec('12 재연결 뒤 중계', m, s)
    await a.send(json.dumps({'type': 'END_SESSION', 'sessionCode': code})); m, s = await wait(b, {'SESSION_ENDED'}); rec('13 세션 종료 알림', m, s)
    for x in (a, b):
        try: await x.close()
        except Exception: pass
async def main():
    n = int(sys.argv[1]) if len(sys.argv) > 1 else 6
    for i in range(n):
        try: await round_(i)
        except Exception as e: fails.append((f'round {i}', repr(e)[:160]))
    names = sorted({k[0] for k in tally}, key=lambda x: int(x.split()[0]))
    for nm in names: print(f'{nm:<34} 통과 {tally[(nm, True)]}/{tally[(nm, True)] + tally[(nm, False)]}')
    for f in fails[:8]: print('  실패:', f)
asyncio.run(main())
