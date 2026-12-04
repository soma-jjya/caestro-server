#!/usr/bin/env bash
# A1 자리(Out of host capacity)가 날 때까지 인스턴스 키우기를 되풀이한다.
# 4 OCPU · 24GB 를 먼저, 안 되면 2 OCPU · 12GB 를 시도하고, 하나라도 되면 멈춘다.
# 성공하면 OCI 가 인스턴스를 재부팅한다(컨테이너는 restart: always 로 다시 뜬다) — 서비스 전환 뒤에는 쓰지 말 것.
# 실행(VM 안): nohup ./resize-retry.sh > ~/resize.log 2>&1 &     확인: tail -f ~/resize.log     중지: pkill -f resize-retry
# 필요: OCI CLI 와 ~/.oci/config(API 키). 성공한 뒤에는 콘솔에서 그 API 키를 지운다.
set -uo pipefail
INTERVAL="${INTERVAL:-300}"   # 시도 간격(초)
ID=$(curl -sf -H "Authorization: Bearer Oracle" http://169.254.169.254/opc/v2/instance/ | python3 -c 'import json,sys;print(json.load(sys.stdin)["id"])')
[ -n "$ID" ] || { echo "인스턴스 ID 를 읽지 못함"; exit 1; }

current() { oci compute instance get --instance-id "$ID" --query 'data."shape-config".ocpus' --raw-output 2>/dev/null | cut -d. -f1; }

while true; do
  now=$(current)
  if [ "${now:-1}" -ge 4 ]; then echo "$(date '+%F %T') 이미 4 OCPU — 끝"; exit 0; fi
  for want in "4 24" "2 12"; do
    set -- $want
    [ "${now:-1}" -ge "$1" ] && continue
    out=$(oci compute instance update --instance-id "$ID" --shape-config "{\"ocpus\":$1,\"memoryInGBs\":$2}" --force 2>&1)
    if [ $? -eq 0 ]; then
      echo "$(date '+%F %T') 성공: $1 OCPU · $2 GB — 곧 재부팅됩니다"
      [ "$1" -ge 4 ] && exit 0
      sleep 600; break          # 2 OCPU 로 올라갔으면 재부팅 뒤 4 OCPU 를 이어서 시도
    fi
    echo "$(date '+%F %T') 실패($1 OCPU): $(echo "$out" | grep -o '"message": "[^"]*"' | head -1)"
  done
  sleep "$INTERVAL"
done
