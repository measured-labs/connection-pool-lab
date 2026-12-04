#!/usr/bin/env bash
# 이미지를 짓는다 — 이 프로젝트에서 앱·분석기 이미지를 짓는 명령은 이것 하나다(테스트 이미지는 scripts/test.sh).
# 코드(빌드 입력 — scripts/lib.sh의 code_hash)가 바뀐 뒤에 한 번 돌린다. 띄우기(up.sh)와 실행(run.sh)은 짓지 않고
# 이미지의 코드 해시 표지가 지금 코드의 해시와 같은지만 본다(다르면 실패하며 이 스크립트를 돌리라고 한다).
#   scripts/build.sh             두 이미지(앱, 분석기)의 표지가 이미 지금 코드의 해시면 짓지 않고 끝낸다
#   FORCE=yes scripts/build.sh   표지와 상관없이 짓는다(코드 해시에 들지 않는 것 — compose.yaml의 build: 절 등 — 을 바꿨을 때)
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib.sh

FORCE=${FORCE:-no}
[[ $FORCE == yes || $FORCE == no ]] || die "FORCE '$FORCE' 는 yes|no"
hash=$(code_hash) || die "코드 해시를 계산하지 못했다"
if [[ $FORCE == no ]]; then
  # 표지 확인의 실패 문장(표준 오류)만 받는다 — 확인이 통과하면 짓지 않는다.
  if why=$( (require_images) 2>&1 > /dev/null); then
    log "두 이미지의 표지가 이미 지금 코드의 해시($hash)다 — 짓지 않는다(그래도 지으려면 FORCE=yes)"
    exit 0
  fi
  log "짓는다 — 표지 확인: ${why##*$'\n'}"
fi
log "이미지 짓기(앱 + 분석기) — 코드 해시 $hash"
"${COMPOSE[@]}" --profile tools build --build-arg CODE_HASH="$hash" app analyzer
require_images >&2
log "지음 — 표지 확인됨"
