#!/usr/bin/env bash
# 1분마다 서버 상태를 보고, 나빠지거나 돌아왔을 때만 Discord 로 알린다(같은 상태가 이어지면 조용하다).
# 보는 것: 컨테이너(앱 2대 · caddy · mysql · valkey · coturn) 상태, 바깥 주소로 준비 상태 응답, 디스크 · 메모리 사용률.
# 등록(VM 안): (crontab -l 2>/dev/null; echo '* * * * * /opt/peakpic/oci/watchdog.sh >> $HOME/watchdog.log 2>&1') | crontab -
# 시험: ./watchdog.sh test     웹훅은 secrets/application-oci.properties 의 Discord 주소를 쓴다(화면에 찍지 않는다).
# 한계: VM 자체가 꺼지면 이 스크립트도 못 돈다 → 바깥에서 보는 감시(업타임 모니터)를 따로 둔다.
set -uo pipefail
cd "$(dirname "$0")"
STATE=/tmp/peakpic-watchdog.state
HOOK=$(cat secrets/application-oci.properties secrets/application-oci.yml 2>/dev/null | tr -d '\\' | grep -oE 'https://(ptb\.|canary\.)?discord(app)?\.com/api/webhooks/[^[:space:]"'\'']+' | head -1)
[ -n "$HOOK" ] || { echo "$(date '+%F %T') Discord 웹훅을 찾지 못함"; exit 1; }
HOST=$(grep -E '^API_HOST=' .env | cut -d= -f2-); HOST=${HOST:-api-oci.peakpic.app}
say() { curl -s -o /dev/null -m 10 -H 'Content-Type: application/json' -d "$(python3 -c 'import json,sys; print(json.dumps({"content": sys.argv[1][:1900]}))' "$1")" "$HOOK"; }

if [ "${1:-}" = test ]; then say "🔔 [OCI $HOST] 감시 알림 시험입니다. 이 메시지가 보이면 연결된 것입니다."; echo "시험 메시지를 보냄"; exit 0; fi

bad=()
for c in app-a app-b caddy mysql valkey coturn; do
  st=$(docker inspect -f '{{.State.Status}}{{if .State.Health}}/{{.State.Health.Status}}{{end}}' "peakpic-$c-1" 2>/dev/null || echo 없음)
  case "$st" in running|running/healthy) ;; running/starting) ;; *) bad+=("$c: $st") ;; esac
done
# 앱이 한 대라도 살아 있으면 응답하므로, 이것이 실패하면 사용자에게 실제로 안 되는 상태다. 한 번의 튐은 넘기려고 두 번 본다
code=$(curl -s -o /dev/null -m 8 -w '%{http_code}' --resolve "$HOST:443:127.0.0.1" "https://$HOST/actuator/health/readiness")
if [ "$code" != 200 ]; then sleep 5; code=$(curl -s -o /dev/null -m 8 -w '%{http_code}' --resolve "$HOST:443:127.0.0.1" "https://$HOST/actuator/health/readiness"); fi
[ "$code" = 200 ] || bad+=("API 응답 $code")
disk=$(df --output=pcent / | tail -1 | tr -dc 0-9); [ "$disk" -ge 85 ] && bad+=("디스크 ${disk}%")
mem=$(free | awk '/^Mem:/{printf "%d", ($2-$7)*100/$2}'); [ "$mem" -ge 92 ] && bad+=("메모리 ${mem}%")

now=$(IFS='|'; echo "${bad[*]:-}"); was=$(cat "$STATE" 2>/dev/null || true)
[ "$now" = "$was" ] && exit 0
echo "$now" > "$STATE"
if [ -n "$now" ]; then
  say "🚨 [OCI $HOST] 이상 감지: $(IFS=,; echo "${bad[*]}" | sed 's/,/, /g')  (디스크 ${disk}% · 메모리 ${mem}%)"
  echo "$(date '+%F %T') 이상: $now"
else
  say "✅ [OCI $HOST] 정상으로 돌아옴  (디스크 ${disk}% · 메모리 ${mem}%)"
  echo "$(date '+%F %T') 회복"
fi
