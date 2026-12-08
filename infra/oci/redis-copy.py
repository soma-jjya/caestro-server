#!/usr/bin/env python3
"""Redis 의 로그인 유지 정보(refresh:* · withdrawn:*)를 옮긴다. 값은 화면에 찍지 않는다.

  세기:    python3 redis-copy.py count  <host> <port>
  내보내기: python3 redis-copy.py export <host> <port> <파일>          (읽기만 한다: SCAN · DUMP · PTTL)
  넣기:    REDIS_PASSWORD=... python3 redis-copy.py import <host> <port> <파일>   (RESTORE ... REPLACE, 남은 수명 유지)
파일에는 토큰이 들어 있으니 chmod 600 으로 두고 옮긴 뒤 지운다. 필요: Python 3.9+ (추가 패키지 없음).
"""
import base64, collections, json, os, socket, sys

PREFIXES = ('refresh:', 'withdrawn:')


class Redis:
    def __init__(self, host, port, password=None):
        self.f = socket.create_connection((host, int(port)), timeout=15).makefile('rwb')
        if password:
            self.cmd('AUTH', password)

    @staticmethod
    def pack(args):
        out = b'*%d\r\n' % len(args)
        for a in args:
            a = a if isinstance(a, bytes) else str(a).encode()
            out += b'$%d\r\n%s\r\n' % (len(a), a)
        return out

    def cmd(self, *args):
        return self.many([args])[0]

    def many(self, cmds, size=500):
        """여러 명령을 묶어 보낸다(터널 왕복 횟수를 줄인다)."""
        res = []
        for i in range(0, len(cmds), size):
            chunk = cmds[i:i + size]
            self.f.write(b''.join(self.pack(c) for c in chunk)); self.f.flush()
            res += [self.read() for _ in chunk]
        return res

    def read(self):
        line = self.f.readline()[:-2]
        kind, rest = line[:1], line[1:]
        if kind == b'+': return rest
        if kind == b'-': raise RuntimeError(rest.decode())
        if kind == b':': return int(rest)
        if kind == b'$':
            n = int(rest)
            if n < 0: return None
            data = self.f.read(n + 2)[:-2]
            return data
        if kind == b'*': return [self.read() for _ in range(int(rest))]
        raise RuntimeError('알 수 없는 응답')

    def scan(self, match):
        cur = b'0'
        while True:
            cur, keys = self.cmd('SCAN', cur, 'MATCH', match, 'COUNT', 1000)
            yield from keys
            if cur == b'0': return


def main():
    mode, host, port = sys.argv[1:4]
    if mode == 'count':
        r = Redis(host, port, os.environ.get('REDIS_PASSWORD'))
        print('전체 키:', r.cmd('DBSIZE'))
        seen = collections.Counter()
        for k in r.scan('*'):
            seen[k.split(b':', 1)[0].decode(errors='replace') + (':' if b':' in k else '')] += 1
        for p, n in seen.most_common(20):
            print(f'  {p:<28}{n}')
    elif mode == 'export':
        r = Redis(host, port); path = sys.argv[4]; n = collections.Counter()
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, 'w') as out:
            for p in PREFIXES:
                keys = list(set(r.scan(p + '*')))
                res = r.many([c for k in keys for c in (('PTTL', k), ('DUMP', k))])
                for k, ttl, dump in zip(keys, res[0::2], res[1::2]):
                    if dump is None or ttl == -2: continue      # 그 사이 만료
                    out.write(json.dumps([base64.b64encode(k).decode(), max(ttl, 0), base64.b64encode(dump).decode()]) + '\n')
                    n[p] += 1
        print('내보냄:', dict(n), '→', path)
    elif mode == 'import':
        r = Redis(host, port, os.environ.get('REDIS_PASSWORD')); n = 0
        rows = [json.loads(line) for line in open(sys.argv[4])]
        n = len(r.many([('RESTORE', base64.b64decode(k), ttl, base64.b64decode(d), 'REPLACE') for k, ttl, d in rows]))
        print('넣음:', n, '개 / 지금 전체 키:', r.cmd('DBSIZE'))
    else:
        sys.exit(__doc__)


if __name__ == '__main__':
    main()
