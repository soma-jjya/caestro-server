#!/usr/bin/env bash
# 포즈 데이터셋(assets/ 폴더)을 OCI 공개 버킷 peakpic-pose-assets 에 올린다. 앱은 https://peakpic.app/pose/assets/… 로 받는다.
# 사용(VM 안): ./upload-pose-assets.sh ~/pose-assets/assets      (versions.json 이 든 폴더. Mac 에서 rsync 로 먼저 보낸다)
# 지우지 않고 더하거나 덮어쓴다(몇 번 돌려도 된다). 올리기 전에 Mac 에서 pose-assets-check.py 로 점검할 것.
set -euo pipefail
cd "$(dirname "$0")"
SRC="$(cd "${1:?assets 폴더를 넣으세요}" && pwd)"
[ -f "$SRC/versions.json" ] || { echo "$SRC 에 versions.json 이 없음" >&2; exit 1; }
EP=$(grep -E '^S3_ENDPOINT=' .env | cut -d= -f2-)
aws() { docker run --rm --env-file "$HOME/s3.env" -e AWS_REQUEST_CHECKSUM_CALCULATION=when_required -e AWS_RESPONSE_CHECKSUM_VALIDATION=when_required -v "$SRC:/src:ro" amazon/aws-cli --endpoint-url "$EP" "$@"; }
DST=s3://peakpic-pose-assets/assets
# 그림 · 이진 파일은 이름이 버전 폴더에 묶여 바뀌지 않는다 → 오래 캐시. 목록(json)은 짧게
aws s3 sync /src "$DST" --exclude "*" --include "*.jpg"  --content-type image/jpeg --cache-control "public, max-age=31536000, immutable" --only-show-errors
aws s3 sync /src "$DST" --exclude "*" --include "*.png"  --content-type image/png  --cache-control "public, max-age=31536000, immutable" --only-show-errors
aws s3 sync /src "$DST" --exclude "*" --include "*.webp" --content-type image/webp --cache-control "public, max-age=31536000, immutable" --only-show-errors
aws s3 sync /src "$DST" --exclude "*" --include "*.bin"  --content-type application/octet-stream --cache-control "public, max-age=86400" --only-show-errors
aws s3 sync /src "$DST" --exclude "*" --include "*.json" --content-type application/json --cache-control "public, max-age=300" --only-show-errors
echo "올라간 객체: $(aws s3 ls "$DST/" --recursive | wc -l)개 / 보낸 파일: $(find "$SRC" -type f \( -name '*.jpg' -o -name '*.png' -o -name '*.webp' -o -name '*.bin' -o -name '*.json' \) | wc -l)개"
