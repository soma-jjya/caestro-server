#!/usr/bin/env bash
# DB 를 통째로 떠서 VM 바깥(Object Storage 의 peakpic-backups)에 올리고, 7일 지난 백업을 지운다.
# 사용(VM 안): ./backup-db.sh        매일 03:00(한국 시간) 자동 실행: crontab -e 에 아래 한 줄
#   0 18 * * * /opt/peakpic/oci/backup-db.sh >> $HOME/backup.log 2>&1      (VM 시계는 UTC 라 18:00 = 한국 03:00)
# 필요: ~/s3.env(OCI 고객 비밀 키), .env 의 S3_ENDPOINT · MYSQL_ROOT_PASSWORD. 비밀값은 화면에 찍지 않는다.
set -euo pipefail
cd "$(dirname "$0")"
BUCKET=peakpic-backups
KEEP_DAYS="${KEEP_DAYS:-7}"
EP=$(grep -E '^S3_ENDPOINT=' .env | cut -d= -f2-)
[ -n "$EP" ] || { echo ".env 에 S3_ENDPOINT 가 없음" >&2; exit 1; }
# 최신 aws-cli 는 큰 파일을 나눠 올릴 때 체크섬을 붙이는데 OCI 가 그 형식을 못 읽는다(MalformedXML) → 필요할 때만 붙이게 한다
aws() { docker run --rm --env-file "$HOME/s3.env" -e AWS_REQUEST_CHECKSUM_CALCULATION=when_required -e AWS_RESPONSE_CHECKSUM_VALIDATION=when_required -v /tmp:/tmp amazon/aws-cli --endpoint-url "$EP" "$@"; }

NAME="peakpic-$(date -u +%Y%m%d-%H%M%S).sql.gz"
OUT="/tmp/$NAME"
trap 'rm -f "$OUT"' EXIT
# 컨테이너 안의 환경변수로 로그인한다(명령줄 · 로그에 비밀번호가 남지 않는다). 읽는 동안 쓰기를 막지 않는다(--single-transaction)
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump -uroot --single-transaction --routines --triggers --set-gtid-purged=OFF --no-tablespaces peakpic' | gzip > "$OUT"
gzip -t "$OUT"
SIZE=$(stat -c %s "$OUT")
[ "$SIZE" -gt 100000 ] || { echo "$(date '+%F %T') 실패: 덤프가 너무 작음(${SIZE}바이트)" >&2; exit 1; }
aws s3 cp "$OUT" "s3://$BUCKET/$NAME" --only-show-errors

# 7일 지난 것 지우기. 파일 이름의 날짜로 판단한다
CUT=$(date -u -d "-$KEEP_DAYS days" +%Y%m%d)
aws s3 ls "s3://$BUCKET/" | awk '{print $4}' | grep -E '^peakpic-[0-9]{8}-[0-9]{6}\.sql\.gz$' | while read -r f; do
  d=${f#peakpic-}; d=${d%%-*}
  [ "$d" -lt "$CUT" ] && aws s3 rm "s3://$BUCKET/$f" --only-show-errors && echo "지움: $f"
done || true
echo "$(date '+%F %T') 백업 완료: $NAME (${SIZE}바이트), 남은 백업 $(aws s3 ls "s3://$BUCKET/" | wc -l)개"
