#!/usr/bin/env bash
# S3 에서 받아 둔 사진 · 그림을 OCI Object Storage 로 올린다. 파일 종류(Content-Type) · 캐시 설정은 manifest.tsv 대로 유지한다.
# 사용(VM 안): ./upload-photos.sh ~/s3-copy        (~/s3-copy 아래에 <버킷 이름>/<키> 파일들과 manifest.tsv)
# 필요: ~/s3.env(OCI 고객 비밀 키), .env 의 S3_ENDPOINT. 이미 있는 객체는 같은 내용으로 덮어쓴다(몇 번 돌려도 된다).
set -euo pipefail
cd "$(dirname "$0")"
SRC="${1:?받아 둔 폴더를 넣으세요}"
EP=$(grep -E '^S3_ENDPOINT=' .env | cut -d= -f2-)
[ -n "$EP" ] || { echo ".env 에 S3_ENDPOINT 가 없음" >&2; exit 1; }
n=0
while IFS=$'\t' read -r bucket key ctype cache; do
  args=(--content-type "$ctype")
  [ "$cache" != "None" ] && args+=(--cache-control "$cache")
  docker run --rm --env-file ~/s3.env -v "$SRC:/src:ro" amazon/aws-cli s3 cp "/src/$bucket/$key" "s3://$bucket/$key" \
    --endpoint-url "$EP" "${args[@]}" --only-show-errors
  n=$((n + 1))
done < "$SRC/manifest.tsv"
echo "올린 파일: $n개"
for b in peakpic-catalog-assets peakpic-fill-images; do
  echo "$b: $(docker run --rm --env-file ~/s3.env amazon/aws-cli s3 ls "s3://$b" --recursive --endpoint-url "$EP" | wc -l)개"
done
