#!/usr/bin/env python3
"""포즈 데이터셋 점검: 앱(Android PoseAssetLoader · iOS)이 읽는 파일이 다 있고 서로 맞는지 본다.

  폴더:  python3 pose-assets-check.py ~/Downloads/assets            (versions.json 이 든 폴더)
  주소:  python3 pose-assets-check.py https://peakpic.app/pose/assets (올린 뒤. 그림은 버전 · 종류마다 몇 장만 본다)
보는 것: versions.json → 버전마다 meta.json · index/bones/vecpose/mirror.bin 의 크기(num_vectors 와 맞는지) · bg.bin(선택),
        샷마다 thumb · preview(.jpg) · guide · canny(.png) · cutout(.webp) — 그림은 샷의 src 가 가리키는 버전 폴더에서 찾는다,
        scene/posture.json · scene/place_head.json.
"""
import json, os, random, sys, urllib.request

JOINTS, BONES, BG_BYTES = 14, 13, 144
KINDS = {'thumb': 'jpg', 'preview': 'jpg', 'guide': 'png', 'canny': 'png', 'cutout': 'webp'}
root = sys.argv[1].rstrip('/') if len(sys.argv) > 1 else sys.exit(__doc__)
REMOTE = root.startswith('http')
problems = []


def size(path):
    """파일 크기. 없으면 None."""
    if not REMOTE:
        p = os.path.join(root, path)
        return os.path.getsize(p) if os.path.isfile(p) else None
    req = urllib.request.Request(f'{root}/{path}', headers={'User-Agent': 'peakpic-smoke/1.0'})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return len(r.read())
    except Exception:
        return None


def text(path):
    if not REMOTE:
        p = os.path.join(root, path)
        return open(p, encoding='utf-8').read() if os.path.isfile(p) else None
    req = urllib.request.Request(f'{root}/{path}', headers={'User-Agent': 'peakpic-smoke/1.0'})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.read().decode()
    except Exception:
        return None


def bad(msg):
    problems.append(msg); print('  문제  ' + msg)


raw = text('versions.json')
if raw is None:
    sys.exit(f'versions.json 이 없습니다: {root}  (assets 폴더를 가리켰는지 확인)')
versions = json.loads(raw)
print(f'버전: {versions}')
for name in ('scene/posture.json', 'scene/place_head.json'):
    print(('  있음  ' if size(name) else '  없음  ') + name) if size(name) else bad(f'{name} 없음')

for v in versions:
    raw = text(f'{v}/meta.json')
    if raw is None:
        bad(f'{v}/meta.json 없음'); continue
    meta = json.loads(raw); n = meta['num_vectors']
    shots = [s for p in meta['poses'] for s in p['shots']]
    print(f'\n== {v}: 포즈 {len(meta["poses"])}개 · 샷 {len(shots)}개 · 벡터 {n}개')
    for f, want in (('index.bin', n * JOINTS * 2 * 2), ('bones.bin', n * BONES * 2), ('vecpose.bin', n * 2), ('mirror.bin', n)):
        got = size(f'{v}/{f}')
        if got is None: bad(f'{v}/{f} 없음')
        elif got != want: bad(f'{v}/{f} 크기 {got} ≠ 기대 {want} (meta.json 과 다른 실행에서 나온 파일일 수 있음)')
        else: print(f'  맞음  {f} ({got:,}바이트)')
    bg = size(f'{v}/bg.bin')
    if bg is None: print('  참고  bg.bin 없음(선택 — 장소 맞춤 추천만 빠진다)')
    elif bg % BG_BYTES: bad(f'{v}/bg.bin 크기 {bg} 가 {BG_BYTES} 의 배수가 아님')
    else: print(f'  맞음  bg.bin ({bg // BG_BYTES}샷)')
    check = shots if not REMOTE else random.sample(shots, min(8, len(shots)))
    for kind, ext in KINDS.items():
        missing = [s['shot'] for s in check if not size(f'{s.get("src") or v}/{kind}/{s["shot"]}.{ext}')]
        label = f'{kind}/*.{ext}'
        if missing: bad(f'{v} {label}: {len(missing)}/{len(check)}장 없음 (예: {missing[0]})')
        else: print(f'  맞음  {label} {len(check)}장' + (' (표본)' if REMOTE else ''))

print(f'\n결과: 문제 {len(problems)}건' + ('' if problems else ' — 올려도 됩니다'))
sys.exit(1 if problems else 0)
