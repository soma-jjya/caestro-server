#!/usr/bin/env bash
# 1분마다 서버 상태를 보고, 나빠지거나 돌아왔을 때만 Discord 로 알린다(같은 상태가 이어지면 조용하다).
# 보는 것: 컨테이너 상태, 실제 주소의 준비 상태 응답, 디스크 · 메모리 · Valkey 메모리, 그리고 지표 기준(5xx · 응답 지연 · 차단 회로 · 알림 대기열 · DB 풀 · 힙).
# 이상의 종류가 바뀔 때도 알린다(예: 5xx 만 있다가 차단 회로까지 열리면 한 번 더).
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

bad=()   # "열쇠=사람이 읽는 설명". 열쇠가 같으면 숫자가 달라져도 같은 상태로 본다(같은 일로 매분 울리지 않게)
for c in app-a app-b caddy mysql valkey coturn prometheus; do
  st=$(docker inspect -f '{{.State.Status}}{{if .State.Health}}/{{.State.Health.Status}}{{end}}' "peakpic-$c-1" 2>/dev/null || echo 없음)
  case "$st" in running|running/healthy|running/starting) ;; *) bad+=("ct-$c=$c 컨테이너 $st") ;; esac
done
# 앱이 한 대라도 살아 있으면 응답하므로, 이것이 실패하면 사용자에게 실제로 안 되는 상태다. 한 번의 튐은 넘기려고 두 번 본다
probe() { curl -s -o /dev/null -m 8 -w '%{http_code}' --resolve "$HOST:443:127.0.0.1" "https://$HOST/actuator/health/readiness"; }
code=$(probe); if [ "$code" != 200 ]; then sleep 5; code=$(probe); fi
[ "$code" = 200 ] || bad+=("api=API 응답 $code")
disk=$(df --output=pcent / | tail -1 | tr -dc 0-9); [ "$disk" -ge 85 ] && bad+=("disk=디스크 ${disk}%")
mem=$(free | awk '/^Mem:/{printf "%d", ($2-$7)*100/$2}'); [ "$mem" -ge 92 ] && bad+=("mem=메모리 ${mem}%")
# Valkey 는 maxmemory 에 닿으면 쓰기를 거절한다(noeviction) → 75% 부터 알린다(AWS 의 Redis 메모리 알람과 같은 기준)
vk=$(docker compose exec -T valkey sh -c 'valkey-cli -a "$VALKEY_PASSWORD" --no-auth-warning INFO memory' 2>/dev/null | tr -d '\r' | awk -F: '/^used_memory:/{u=$2} /^maxmemory:/{m=$2} END{if(m>0) printf "%d", u*100/m}')
[ -n "$vk" ] && [ "$vk" -ge 75 ] && bad+=("valkey-mem=Valkey 메모리 ${vk}%")

# 지표 기준 알림: Prometheus 에 물어 값이 하나라도 나오면 위반이다(식이 조건까지 담는다). 기준의 근거는 README "알림 기준"
PROM=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' peakpic-prometheus-1 2>/dev/null)
rule() {  # 열쇠  설명(%s 자리에 값)  PromQL
  [ -n "$PROM" ] || return 0
  local v
  v=$(curl -s -m 5 -G "http://$PROM:9090/api/v1/query" --data-urlencode "query=$3" \
      | python3 -c 'import json,sys
try: r = json.load(sys.stdin)["data"]["result"]
except Exception: r = []
print(("%.3g" % max(float(x["value"][1]) for x in r)) if r else "")' 2>/dev/null)
  [ -n "$v" ] && bad+=("$1=$(printf "$2" "$v")")
  return 0
}
APP='job="peakpic-backend"'
rule 5xx      '서버 오류(5xx) 5분간 %s건'            "sum(increase(http_server_requests_seconds_count{$APP,status=~\"5..\"}[5m])) > 5"
rule slow     '평균 응답 %s초(5분, 요청 30건 이상)'   "(sum(rate(http_server_requests_seconds_sum{$APP,uri!~\"/actuator.*\"}[5m])) / sum(rate(http_server_requests_seconds_count{$APP,uri!~\"/actuator.*\"}[5m])) > 1) and (sum(increase(http_server_requests_seconds_count{$APP,uri!~\"/actuator.*\"}[5m])) > 30)"
rule circuit  '외부 연동 차단 회로 열림 %s개'          "count(resilience4j_circuitbreaker_state{$APP,state=~\"open|forced_open\"} == 1) > 0"
rule outbox   '알림 대기열에서 가장 오래된 것 %s초'     "max(notification_outbox_oldest_age_seconds{$APP}) > 300"
rule noti-dead '보내지 못하고 버린 알림 %s건(1시간)'    "sum(increase(notification_consumed_total{$APP,result=\"dead\"}[1h])) > 0"
rule dbpool   'DB 연결을 기다리는 요청 평균 %s개(5분)'  "max(avg_over_time(hikaricp_connections_pending{$APP}[5m])) > 1"
rule heap     'JVM 힙 사용률 %s(10분 내내)'           "min_over_time((sum by (instance_id) (jvm_memory_used_bytes{$APP,area=\"heap\"}) / sum by (instance_id) (jvm_memory_max_bytes{$APP,area=\"heap\"}))[10m:1m]) > 0.9"
rule scrape   '지표를 못 긁는 앱 %s대(5분 내내)'       "count(max_over_time(up{$APP}[5m]) == 0) > 0"

keys=$(for b in "${bad[@]:-}"; do echo "${b%%=*}"; done | sort | paste -sd'|')
msgs=$(for b in "${bad[@]:-}"; do echo "${b#*=}"; done | paste -sd',' | sed 's/,/, /g')
now="$keys"; was=$(cat "$STATE" 2>/dev/null || true)
[ "$now" = "$was" ] && exit 0
echo "$now" > "$STATE"
if [ -n "$now" ]; then
  say "🚨 [OCI $HOST] 이상 감지: $msgs  (디스크 ${disk}% · 메모리 ${mem}%)"
  echo "$(date '+%F %T') 이상: $msgs"
else
  say "✅ [OCI $HOST] 정상으로 돌아옴  (디스크 ${disk}% · 메모리 ${mem}%)"
  echo "$(date '+%F %T') 회복"
fi
