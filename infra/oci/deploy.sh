#!/usr/bin/env bash
# 무중단 배포: 앱 컨테이너를 한 대씩 새 이미지로 바꾼다. mysql · valkey 는 건드리지 않는다.
# 사용: ./deploy.sh <이미지 태그(커밋 SHA)>   — 이미지는 미리 VM 에 올라와 있어야 한다(deploy-oci.yml 이 docker load 로 올린다)
set -euo pipefail
cd "$(dirname "$0")"
TAG="${1:?이미지 태그를 넣으세요}"
REPO=$(grep -E '^APP_IMAGE=' .env | cut -d= -f2 | sed -E 's/:[^:]*$//')
docker image inspect "$REPO:$TAG" >/dev/null 2>&1 || { echo "이미지가 없습니다: $REPO:$TAG" >&2; exit 1; }
PREV=$(grep -E '^APP_IMAGE=' .env | cut -d= -f2)
sed -i.bak -E "s#^APP_IMAGE=.*#APP_IMAGE=$REPO:$TAG#" .env

wait_ready() {
  for _ in $(seq 1 60); do
    [ "$(docker inspect -f '{{.State.Health.Status}}' "peakpic-$1-1" 2>/dev/null)" = healthy ] && return 0
    sleep 5
  done
  return 1
}

for svc in app-a app-b; do
  echo "== $svc 교체"
  docker compose up -d --no-deps "$svc"   # 기존 컨테이너는 종료 신호(SIGTERM) 뒤 세션을 정리하고 내려간다
  if ! wait_ready "$svc"; then
    # 새 이미지가 5분 안에 준비되지 않으면 이 컨테이너만 이전 이미지로 되돌리고 멈춘다(다른 한 대는 그대로 서비스 중)
    echo "$svc 이(가) 준비되지 않음 — $PREV 로 되돌립니다" >&2
    sed -i -E "s#^APP_IMAGE=.*#APP_IMAGE=$PREV#" .env
    docker compose up -d --no-deps "$svc"
    exit 1
  fi
done
# 지금 것과 바로 앞 것만 남기고 오래된 앱 이미지를 지운다(디스크)
docker images "$REPO" --format '{{.Tag}}' | grep -vx -e "$TAG" -e "${PREV##*:}" | xargs -r -I{} docker rmi "$REPO:{}" >/dev/null 2>&1 || true
echo "배포 완료: $REPO:$TAG"
