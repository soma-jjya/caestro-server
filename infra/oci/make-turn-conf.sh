#!/usr/bin/env bash
# coturn 설정(secrets/turnserver.conf)을 만든다. 비밀값은 secrets/application-oci.properties 의 turn.secret 을 그대로 쓴다
# (앱이 이 값으로 서명한 임시 자격증명을 coturn 이 같은 값으로 검증한다). 값은 화면에 찍지 않는다.
# 사용(VM 안): ./make-turn-conf.sh <공인 IP>
set -euo pipefail
cd "$(dirname "$0")"
PUBLIC_IP="${1:?공인 IP 를 넣으세요}"
PRIVATE_IP=$(hostname -I | awk '{print $1}')
SECRET=$(grep -E '^turn\.secret=' secrets/application-oci.properties | cut -d= -f2-)
[ -n "$SECRET" ] || { echo "turn.secret 을 찾지 못함" >&2; exit 1; }
{
  echo "listening-port=3478"
  echo "external-ip=${PUBLIC_IP}/${PRIVATE_IP}"
  echo "min-port=49160"
  echo "max-port=49400"
  echo "use-auth-secret"
  echo "static-auth-secret=${SECRET}"
  echo "realm=peakpic.app"
  echo "fingerprint"
  echo "no-cli"
  echo "no-tls"
  echo "no-dtls"
  echo "no-multicast-peers"
  echo "denied-peer-ip=10.0.0.0-10.255.255.255"
  echo "denied-peer-ip=172.16.0.0-172.31.255.255"
  echo "denied-peer-ip=192.168.0.0-192.168.255.255"
} > secrets/turnserver.conf
chmod 644 secrets/turnserver.conf   # coturn 컨테이너(다른 사용자)가 읽어야 한다. secrets/ 폴더 자체는 700 이다
echo "만듦: secrets/turnserver.conf (external-ip=${PUBLIC_IP}/${PRIVATE_IP}, 중계 포트 49160-49400)"
