#!/usr/bin/env bash
# DB와 앱을 띄운다(호스트 포트 8091 — DB는 호스트에 열지 않는다). 이미지는 짓지 않는다 — scripts/build.sh로 지어 둔 이미지의
# 코드 해시 표지가 지금 코드의 해시와 같은지 보고(아니면 띄우지 않고 실패), 띄운 뒤 앱이 그 이미지로 떠 있는지 본다.
# 조건은 환경 변수로 준다(compose.yaml이 읽는다): POOL_SIZE(기본 10), POOL_CONNECTION_TIMEOUT_MS(기본 30000),
#   VIRTUAL_THREADS(기본 false), SAMPLE_INTERVAL_MS(기본 50). 이미 떠 있으면 바뀐 조건으로 앱만 다시 만든다(DB와 데이터는 그대로).
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib.sh

# 명령이 실패하면 멈춘다 — 빈 출력을 "떠 있는 것이 없다"·"포트가 비어 있다"로 읽지 않게.
ours=$("${COMPOSE[@]}" ps -q app) || die "이 프로젝트의 컨테이너 목록을 읽지 못했다(docker compose ps)"
if [[ -z $ours ]]; then
  listening=$(ss -ltnH "sport = :${APP_PORT}") || die "포트 ${APP_PORT}를 확인하지 못했다(ss)"
  [[ -z $listening ]] || die "호스트 포트 ${APP_PORT}를 이미 누가 쓴다 — 다른 프로젝트의 것을 건드리지 않으려고 멈춘다"
fi

log "이미지 확인(짓지 않는다)"
require_images > /dev/null
log "띄우기 — POOL_SIZE=${POOL_SIZE:-10} POOL_CONNECTION_TIMEOUT_MS=${POOL_CONNECTION_TIMEOUT_MS:-30000} VIRTUAL_THREADS=${VIRTUAL_THREADS:-false} SAMPLE_INTERVAL_MS=${SAMPLE_INTERVAL_MS:-50}"
"${COMPOSE[@]}" up -d --no-build postgres app
wait_ready
require_running
require_images running > /dev/null
log "준비됨: $APP_URL (데이터가 없으면 scripts/load-data.sh)"
