#!/usr/bin/env bash
# 핵심 장면(설계 문서 단계 3): 풀 3에 느린 조회 5건을 한꺼번에 보내고, 풀의 사용 중·대기 수와 그 사이 빠른 조회 하나의 응답 시간을 보인다.
# 사람이 직접 돌려 보는 것 — 기록을 남기지 않는다(재는 것은 scripts/run.sh calibration).
#   POOL_SIZE=3 scripts/up.sh && scripts/load-data.sh   # 한 번
#   scripts/scene-pool3.sh
# 기대: 사용 중 3, 대기 2(느린 조회 둘). 빠른 조회는 먼저 든 느린 조회 셋 가운데 하나가 끝날 때까지 응답하지 않는다.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib.sh

command -v jq > /dev/null || die "jq가 없다"
pool=$(curl -sf "$APP_URL/settings" | jq -r .hikari.maximumPoolSize) || die "앱이 떠 있지 않다 — POOL_SIZE=3 scripts/up.sh"
[[ $pool == 3 ]] || die "앱의 풀 크기가 $pool 다 — POOL_SIZE=3 scripts/up.sh 로 다시 띄운다"
curl -sf -X DELETE "$APP_URL/records" > /dev/null || die "DELETE /records 실패"

now_ms() { date +%s%3N; }
pool_line() { # 가장 최근 풀 표본 한 줄
  curl -sf "$APP_URL/samples" | jq -r '.samples[-1] | "사용 중 \(.active) · 쉬는 중 \(.idle) · 대기 \(.awaiting) · 전체 \(.total)"'
}
t0=$(now_ms)
echo "느린 조회 5건을 동시에 보낸다(조건 lower(customer_email) = ... — 인덱스 없음. 혼자 돌면 약 3초, 여럿이 CPU를 나누면 더 길다)"
pids=()
for i in 1 2 3 4 5; do
  curl -s -o /dev/null -w "  느린 조회 $i: %{http_code}, %{time_total}s\n" -H "X-Request-Id: scene-slow-$i" \
    "$APP_URL/orders/count-by-email?email=customer123@example.com" &
  pids+=($!)
done
sleep 0.5
echo "[$(( $(now_ms) - t0 ))ms] 풀: $(pool_line)"
echo "[$(( $(now_ms) - t0 ))ms] 빠른 조회 하나(기본키로 한 행)를 보낸다…"
curl -s -o /dev/null -w "  빠른 조회: %{http_code}, %{time_total}s\n" -H "X-Request-Id: scene-fast-1" "$APP_URL/orders/42" &
fast_pid=$!
while kill -0 "$fast_pid" 2> /dev/null; do
  echo "[$(( $(now_ms) - t0 ))ms] 풀: $(pool_line)"
  sleep 1
done
wait "$fast_pid"
echo "[$(( $(now_ms) - t0 ))ms] 빠른 조회가 끝났다. 느린 조회를 기다린다…"
for p in "${pids[@]}"; do wait "$p"; done
sleep 0.2
echo "[$(( $(now_ms) - t0 ))ms] 끝. 풀: $(pool_line)"
echo
echo "요청별 시각 기록(연결 대기 = 연결을 얻은 때 − 달라고 한 때, 쿼리 = 쿼리 끝 − 시작):"
curl -sf "$APP_URL/timings" | jq -r '.[] | "  \(.requestId): 연결 대기 \(((.acquireEndUs - .acquireStartUs) / 1000 | floor))ms, 쿼리 \(if .queryEndUs then ((.queryEndUs - .queryStartUs) / 1000 | floor | tostring) + "ms" else "-" end), \(.result)"'
