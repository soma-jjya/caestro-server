#!/usr/bin/env bash
# 전환(또는 리허설) 때 VM 에서: cutover-mac.sh 가 보낸 DB · Redis · 사진을 넣고 앱을 다시 띄운다.
# 사용: ./cutover-vm.sh rehearsal     지금 주소(api-oci) 그대로, 푸시 꺼 둔 채 데이터만 다시 넣는다
#       ./cutover-vm.sh photos        사진만 올린다(앱은 그대로)
#       ./cutover-vm.sh final         운영 주소(api.peakpic.app)로 바꾸고 푸시를 켠다 — Cloudflare api 레코드를 먼저 이 VM 으로 돌려 둘 것(인증서 발급)
set -euo pipefail
cd "$(dirname "$0")"
MODE="${1:?rehearsal 또는 final}"
if [ "$MODE" = photos ]; then ./upload-photos.sh ~/s3-copy; exit 0; fi   # 사진만 미리 올릴 때(앱은 그대로 돈다)
[ "$MODE" = rehearsal ] || [ "$MODE" = final ] || { echo "rehearsal · final · photos 중 하나" >&2; exit 1; }
for f in cutover.sql.gz counts.tsv redis.jsonl; do [ -s "secrets/$f" ] || { echo "secrets/$f 가 없음 — Mac 에서 cutover-mac.sh 먼저" >&2; exit 1; }; done
T0=$(date +%s); lap() { echo "[$(( $(date +%s) - T0 ))초] $*"; }
sql() { docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N peakpic'; }

docker compose stop app-a app-b >/dev/null 2>&1          # 넣는 동안 앱이 DB · Redis 를 건드리지 않게
lap "앱 2대 멈춤"

gunzip -c secrets/cutover.sql.gz | sql
Q=$(echo "SET SESSION group_concat_max_len=100000; SELECT GROUP_CONCAT(CONCAT('SELECT ''',table_name,''',COUNT(*) FROM \`',table_name,'\`') ORDER BY table_name SEPARATOR ' UNION ALL ') FROM information_schema.tables WHERE table_schema='peakpic' AND table_type='BASE TABLE'" | sql)
echo "SET SESSION group_concat_max_len=100000; $Q" | sql > /tmp/counts-here.tsv
if diff <(sort secrets/counts.tsv) <(sort /tmp/counts-here.tsv) > /tmp/counts.diff; then
  lap "DB 복원 · 행 수 일치: 표 $(wc -l < secrets/counts.tsv)개, 전체 $(awk '{s+=$2} END{print s}' secrets/counts.tsv)행"
else
  echo "행 수가 다름 — 여기서 멈춤(앱은 멈춘 상태). 차이:" >&2; cat /tmp/counts.diff >&2; exit 1
fi

docker compose exec -T valkey sh -c 'valkey-cli -a "$VALKEY_PASSWORD" --no-auth-warning FLUSHALL' >/dev/null   # 리허설 때 쌓인 키를 비우고 운영 것만 넣는다
VK=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' peakpic-valkey-1)
REDIS_PASSWORD=$(grep -E '^VALKEY_PASSWORD=' .env | cut -d= -f2-) python3 redis-copy.py import "$VK" 6379 secrets/redis.jsonl
lap "Redis 넣음"

if [ -z "${SKIP_PHOTOS:-}" ]; then ./upload-photos.sh ~/s3-copy; lap "사진 올림"; fi   # 미리 올렸으면 SKIP_PHOTOS=1

if [ "$MODE" = final ]; then
  cp .env .env.before-cutover; cp secrets/application-oci.yml secrets/application-oci.yml.before-cutover
  sed -i -E 's#^API_HOST=.*#API_HOST=api.peakpic.app#' .env
  grep -q '^API_HOST=' .env || echo 'API_HOST=api.peakpic.app' >> .env   # 줄이 없으면(기본값으로 돌던 경우) 새로 넣는다
  grep -q '^CADDY_HOSTS=' .env || echo 'CADDY_HOSTS=api.peakpic.app, api-oci.peakpic.app' >> .env
  sed -i -E '/^push:/,/^[^ ]/ s#^(  enabled:) *false#\1 true#' secrets/application-oci.yml
  grep -A1 '^push:' secrets/application-oci.yml | grep -q 'enabled: true' || { echo "push.enabled 를 못 바꿈" >&2; exit 1; }
  lap "운영 주소 · 푸시 켬"
fi

docker compose up -d caddy app-a app-b >/dev/null 2>&1
for svc in app-a app-b; do
  for _ in $(seq 1 60); do [ "$(docker inspect -f '{{.State.Health.Status}}' "peakpic-$svc-1" 2>/dev/null)" = healthy ] && break; sleep 3; done
  [ "$(docker inspect -f '{{.State.Health.Status}}' "peakpic-$svc-1")" = healthy ] || { echo "$svc 가 준비되지 않음: docker compose logs --tail 50 $svc" >&2; exit 1; }
done
rm -f secrets/redis.jsonl          # 토큰이 든 파일은 바로 지운다(덤프는 되돌릴 때를 위해 남긴다)
lap "앱 2대 준비됨 — 끝 ($MODE)"
