"""TURN 중계 확인: 게스트로 임시 자격증명을 받아 Allocate → 권한 → 바깥 소켓 ↔ 중계 주소 양방향 전달까지 본다.
사용: python3 infra/oci/turn-check.py https://api-oci.peakpic.app   (자격증명은 출력하지 않는다)"""
import hashlib, hmac, json, os, re, socket, struct, sys, urllib.request, uuid
BASE = (sys.argv[1] if len(sys.argv) > 1 else 'https://api-oci.peakpic.app').rstrip('/')
def call(method, path, token=None, body=None):
    req = urllib.request.Request(BASE + path, data=json.dumps(body).encode() if body else None, method=method)
    req.add_header('User-Agent', 'peakpic-smoke/1.0')
    if body: req.add_header('Content-Type', 'application/json')
    if token: req.add_header('Authorization', 'Bearer ' + token)
    with urllib.request.urlopen(req, timeout=20) as r: return json.loads(r.read())
token = call('POST', '/auth/guest', body={'deviceId': 'smoke-turn-' + uuid.uuid4().hex[:8]})['accessToken']
turn = next(s for s in call('GET', '/turn-credentials', token)['iceServers'] if s.get('username'))
host = re.match(r'turn:([^:?]+)', turn['urls'][0]).group(1)
USER, PW, SRV, MAGIC = turn['username'], turn['credential'], (host, 3478), 0x2112A442

def attr(t, v): return struct.pack('!HH', t, len(v)) + v + b'\0' * (-len(v) % 4)
def xaddr(ip, port):
    return struct.pack('!BBH', 0, 1, port ^ (MAGIC >> 16)) + bytes(a ^ b for a, b in zip(socket.inet_aton(ip), struct.pack('!I', MAGIC)))
def unx(v):
    return socket.inet_ntoa(bytes(a ^ b for a, b in zip(v[4:8], struct.pack('!I', MAGIC)))), struct.unpack('!H', v[2:4])[0] ^ (MAGIC >> 16)
def msg(mtype, attrs, key=None):
    tid = os.urandom(12); body = b''.join(attrs)
    if key:
        head = struct.pack('!HHI', mtype, len(body) + 24, MAGIC) + tid
        body += attr(0x0008, hmac.new(key, head + body, hashlib.sha1).digest())
    return struct.pack('!HHI', mtype, len(body), MAGIC) + tid + body
def parse(d):
    t, ln = struct.unpack('!HH', d[:4]); out, i = {}, 20
    while i < 20 + ln:
        at, al = struct.unpack('!HH', d[i:i+4]); out[at] = d[i+4:i+4+al]; i += 4 + al + (-al % 4)
    return t, out

s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.settimeout(5)
def rt(m): s.sendto(m, SRV); return parse(s.recvfrom(2048)[0])
t, a = rt(msg(0x0003, [attr(0x0019, b'\x11\0\0\0')]))
assert t == 0x0113, hex(t)
realm, nonce = a[0x0014], a[0x0015]
key = hashlib.md5(USER.encode() + b':' + realm + b':' + PW.encode()).digest()
auth = [attr(0x0006, USER.encode()), attr(0x0014, realm), attr(0x0015, nonce)]
t, a = rt(msg(0x0003, [attr(0x0019, b'\x11\0\0\0')] + auth, key))
if t != 0x0103:
    print('1. Allocate 실패', hex(t), a.get(0x0009, b'')[2:4].hex(), a.get(0x0009, b'')[4:].decode(errors='replace')); raise SystemExit(1)
relay, mine = unx(a[0x0016]), unx(a[0x0020])
print(f'1. Allocate 성공: 중계 주소 {relay[0]}:{relay[1]}, 수명 {struct.unpack("!I", a[0x000d])[0]}초')
t, a = rt(msg(0x0008, [attr(0x0012, xaddr(mine[0], 0))] + auth, key))
print('2. 권한(CreatePermission):', '성공' if t == 0x0108 else f'실패 {hex(t)}')
p = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); p.settimeout(5)
p.sendto(b'peer-to-relay', relay)
try:
    t, a = parse(s.recvfrom(2048)[0])
    print('3. 바깥 → 중계 → 나:', '성공' if t == 0x0017 and a.get(0x0013) == b'peer-to-relay' else f'실패 {hex(t)}', '(상대 주소', unx(a[0x0012]), ')')
    peer = unx(a[0x0012])
    s.sendto(msg(0x0016, [attr(0x0012, xaddr(*peer)), attr(0x0013, b'relay-to-peer')]), SRV)
    d, src = p.recvfrom(2048)
    print('4. 나 → 중계 → 바깥:', '성공' if d == b'relay-to-peer' else '실패', f'(보낸 곳 {src[0]}:{src[1]})')
except socket.timeout:
    print('3~4. 시간 초과: 중계 포트(49160-49400)가 막혔을 수 있음')
rt(msg(0x0004, [attr(0x000d, struct.pack('!I', 0))] + auth, key)); print('5. 할당 해제')
