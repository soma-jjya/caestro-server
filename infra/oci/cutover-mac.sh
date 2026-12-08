#!/usr/bin/env bash
# 전환(또는 리허설) 때 Mac 에서: 운영 DB 덤프 · Redis 로그인 정보 · 사진을 받아 OCI VM 으로 보낸다. 운영 쪽은 읽기만 한다.
# 사용: ./cutover-mac.sh [all|data|photos]   (기본 all. photos = 사진만 미리, data = 멈춘 동안 DB · Redis 만)
#       이어서 VM 에서 ./cutover-vm.sh rehearsal|final|photos
# 필요: Docker 실행 중, ~/.peakpic/cutover.env(아래 변수), ~/.peakpic/db.pw. 비밀값 · 토큰은 화면에 찍지 않는다.
#   TUNNEL_EC2=  RDS_HOST=  REDIS_HOST=  S3_CATALOG=  S3_FILL=  OCI_SSH=ubuntu@<VM IP>  OCI_KEY=~/.ssh/...
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
WHAT="${1:-all}"
. ~/.peakpic/cutover.env
export AWS_PROFILE=peakpic AWS_REGION=ap-northeast-2
WORK=~/.peakpic/cutover; mkdir -p "$WORK"; chmod 700 "$WORK"
T0=$(date +%s); lap() { echo "[$(( $(date +%s) - T0 ))초] $*"; }

tunnel() {  # host 원격포트 로컬포트
  aws ssm start-session --target "$TUNNEL_EC2" --document-name AWS-StartPortForwardingSessionToRemoteHost \
    --parameters "{\"host\":[\"$1\"],\"portNumber\":[\"$2\"],\"localPortNumber\":[\"$3\"]}" > "$WORK/tunnel-$3.log" 2>&1 &
  for _ in $(seq 1 30); do nc -z localhost "$3" 2>/dev/null && return 0; sleep 1; done
  echo "터널이 열리지 않음($3) — $WORK/tunnel-$3.log 확인" >&2; exit 1
}
trap 'pkill -f AWS-StartPortForwardingSessionToRemoteHost 2>/dev/null || true' EXIT
if [ "$WHAT" != photos ]; then
tunnel "$RDS_HOST" 3306 13306
tunnel "$REDIS_HOST" 6379 16379
lap "터널 2개 열림"

my() { docker run --rm -i -e MYSQL_PWD="$(cat ~/.peakpic/db.pw)" mysql:8.4 "$@"; }
my mysqldump -h host.docker.internal -P 13306 -u admin --ssl-mode=REQUIRED --single-transaction --quick --routines --triggers --events \
  --set-gtid-purged=OFF --no-tablespaces --default-character-set=utf8mb4 peakpic 2> "$WORK/dump.err" | gzip > "$WORK/cutover.sql.gz"
gzip -t "$WORK/cutover.sql.gz"; chmod 600 "$WORK/cutover.sql.gz"
gunzip -c "$WORK/cutover.sql.gz" | tail -1 | grep -q 'Dump completed' || { echo "덤프가 끝까지 안 떠짐 — $WORK/dump.err" >&2; exit 1; }
lap "DB 덤프 $(( $(stat -f %z "$WORK/cutover.sql.gz") / 1048576 ))MB"

# 표마다 행 수(복원 뒤 VM 에서 똑같이 세어 맞춰 본다)
Q=$(my mysql -h host.docker.internal -P 13306 -u admin --ssl-mode=REQUIRED -N -e \
  "SET SESSION group_concat_max_len=100000; SELECT GROUP_CONCAT(CONCAT('SELECT ''',table_name,''',COUNT(*) FROM \`',table_name,'\`') ORDER BY table_name SEPARATOR ' UNION ALL ') FROM information_schema.tables WHERE table_schema='peakpic' AND table_type='BASE TABLE'" peakpic 2>/dev/null)
my mysql -h host.docker.internal -P 13306 -u admin --ssl-mode=REQUIRED -N -e "SET SESSION group_concat_max_len=100000; $Q" peakpic 2>/dev/null > "$WORK/counts.tsv"
lap "행 수 기록: 표 $(wc -l < "$WORK/counts.tsv" | tr -d ' ')개"

python3 "$HERE/redis-copy.py" export localhost 16379 "$WORK/redis.jsonl"
lap "Redis 내보냄"

fi

if [ "$WHAT" != data ]; then
S3DIR=~/.peakpic/s3-copy; mkdir -p "$S3DIR"; cd "$S3DIR"
aws s3 sync "s3://$S3_CATALOG" ./peakpic-catalog-assets --delete --only-show-errors
aws s3 sync "s3://$S3_FILL" ./peakpic-fill-images --delete --only-show-errors
python3 - "$S3_CATALOG:peakpic-catalog-assets" "$S3_FILL:peakpic-fill-images" > manifest.tsv <<'PY'
import json, subprocess, sys
def aws(*a): return json.loads(subprocess.check_output(('aws',) + a + ('--output', 'json')) or 'null')
for pair in sys.argv[1:]:
    src, dst = pair.split(':')
    for o in (aws('s3api', 'list-objects-v2', '--bucket', src).get('Contents') or []):
        if o['Key'].endswith('/'): continue          # 콘솔이 만든 빈 폴더 표시는 건너뛴다
        h = aws('s3api', 'head-object', '--bucket', src, '--key', o['Key'])
        print(dst, o['Key'], h.get('ContentType') or 'application/octet-stream', h.get('CacheControl') or 'None', sep='\t')
PY
cd "$HERE"
lap "사진 $(wc -l < "$S3DIR/manifest.tsv" | tr -d ' ')개 받음"

fi
[ -z "${NO_SEND:-}" ] || { lap "NO_SEND: VM 으로 보내지 않고 끝"; exit 0; }
[ "$WHAT" = photos ] || scp -q -i "$OCI_KEY" "$WORK/cutover.sql.gz" "$WORK/counts.tsv" "$WORK/redis.jsonl" "$OCI_SSH:/opt/peakpic/oci/secrets/"
[ "$WHAT" = data ] || rsync -a --delete -e "ssh -i $OCI_KEY" "$S3DIR/" "$OCI_SSH:s3-copy/"
lap "VM 으로 보냄 → 이제 VM 에서: cd /opt/peakpic/oci && ./cutover-vm.sh rehearsal|final"
