#!/usr/bin/env bash
# Prometheus 가 앱 지표를 긁을 때 쓰는 토큰 파일(secrets/metrics_token)을 만든다.
# 값은 secrets/application-oci.yml 의 metrics.token 을 그대로 쓴다(앱이 같은 값으로 검증). 화면에 찍지 않는다.
# 사용(VM 안): ./make-metrics-token.sh
set -euo pipefail
cd "$(dirname "$0")"
TOKEN=$(awk '/^metrics:/{m=1;next} m&&/^[^ #]/{m=0} m&&/^ +token:/{sub(/^ +token: */,"");gsub(/^["'\'']|["'\'']$/,"");print;exit}' secrets/application-oci.yml)
[ -n "$TOKEN" ] || { echo "metrics.token 을 찾지 못함" >&2; exit 1; }
printf '%s' "$TOKEN" > secrets/metrics_token
chmod 644 secrets/metrics_token   # prometheus 컨테이너(다른 사용자)가 읽어야 한다. secrets/ 폴더 자체는 700 이다
echo "만듦: secrets/metrics_token (${#TOKEN}자)"
