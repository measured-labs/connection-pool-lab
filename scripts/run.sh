#!/usr/bin/env bash
# 실행 한 번: 확인 → 이미지 확인(짓지 않는다 — scripts/build.sh) → 설정 기록 → 워밍업 → 기록 비우기 → 부하(+ DB 표본) → 가라앉기
#   → 내보내기 → 이미지 재확인 → 분석.
#   scripts/run.sh <시나리오> <반복 번호>
#   시나리오: calibration(답을 아는 실행 — 느린 조회 5건) | control(대조군 — 느린 조회 없음). 부하 모양은 아래 표, 까닭은 ADR-000 4절.
# 조건은 환경 변수로만 준다 — 앱도 같은 값으로 띄워 둔다(scripts/up.sh). 떠 있는 앱의 /settings가 이 값과 다르면 실행 실패:
#   POOL_SIZE(기본 10), POOL_CONNECTION_TIMEOUT_MS(기본 30000), VIRTUAL_THREADS(기본 false), SAMPLE_INTERVAL_MS(기본 50).
# 같게 둘 조건(컨테이너 자원, PostgreSQL 설정, GC)은 compose.yaml, 앱의 명시한 값은 application.yml이 출처다 — 떠 있는 값과 다르면 실패.
# 기대 파일: EXPECT(주면 꼭 있어야 한다). 주지 않으면 load/expectations/<시나리오>.json — 없으면 실패한다.
#   기대 없이 돌리는 것은 EXPECT=none으로 일부러 고를 때만이다(config.env에 expect=none — 분석기는 늘 0인 지표만 견준다).
# 기록: runs/<시나리오>-<YYYYMMDDTHHMMSS>-r<번호>/ (꼴은 docs/measurement.md 6절)
# 종료 코드: 0 통과 · 1 실행 실패(또는 분석기의 입력 오류) · 2 분석 결과가 기대와 다름.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/lib.sh

SCENARIO=${1:?"시나리오(calibration|control)"}
REP=${2:?"반복 번호"}
[[ $REP =~ ^[0-9]+$ ]] || die "반복 번호 '$REP' 는 0 이상의 정수"

# 부하 모양. RATE·DURATION_SECONDS = 빠른 조회, SLOW_COUNT건을 SLOW_AT_SECONDS에 동시에. MAX_VUS = 빠른 조회의 VU(도착률 × 가장 긴 대기보다 크게).
# 타임아웃: k6 기본 60s를 쓰지 않는다 — 빠른 조회 20s(풀 대기 상한 30s보다 짧다 — 먼저 끊는 쪽이 k6임을 기록), 느린 조회 60s.
case "$SCENARIO" in
  calibration) SLOW_COUNT=5 ;;
  control)     SLOW_COUNT=0 ;;
  *) die "모르는 시나리오 '$SCENARIO'" ;;
esac
RATE=20; DURATION_SECONDS=30; SLOW_AT_SECONDS=10; MAX_VUS=200; FAST_TIMEOUT=20s; SLOW_TIMEOUT=60s
SLOW_EMAIL=customer123@example.com
SETTLE_TIMEOUT_SECONDS=${SETTLE_TIMEOUT_SECONDS:-30}
DB_SAMPLE_INTERVAL=0.2 # 초 — pg_stat_activity 표본(psql \watch 한 세션)
WARMUP_SECONDS=10

POOL_SIZE=${POOL_SIZE:-10}
POOL_CONNECTION_TIMEOUT_MS=${POOL_CONNECTION_TIMEOUT_MS:-30000}
VIRTUAL_THREADS=${VIRTUAL_THREADS:-false}
SAMPLE_INTERVAL_MS=${SAMPLE_INTERVAL_MS:-50}
for v in POOL_SIZE POOL_CONNECTION_TIMEOUT_MS SAMPLE_INTERVAL_MS; do [[ ${!v} =~ ^[1-9][0-9]*$ ]] || die "$v '${!v}' 는 1 이상의 정수"; done
[[ $VIRTUAL_THREADS == true || $VIRTUAL_THREADS == false ]] || die "VIRTUAL_THREADS '$VIRTUAL_THREADS' 는 true|false"
EXPECT=${EXPECT:-load/expectations/${SCENARIO}.json}
[[ $EXPECT == none || -f $EXPECT ]] || die "기대 파일 '$EXPECT' 가 없다 — 기대 없이 돌리려면 EXPECT=none"
PLANNED_FAST=$((RATE * DURATION_SECONDS))
k6_line=$(require_k6)
K6_BIN=$(command -v "${K6:-k6}")

NAME="${SCENARIO}-$(date +%Y%m%dT%H%M%S)-r${REP}"
OUT="runs/${NAME}"
mkdir -p "$OUT/db"
log "실행 $NAME"

# 1. 확인: 두 컨테이너가 떠 있고 앱이 준비됐다. 이미지가 지금 코드로 지어졌고 앱이 그 이미지로 떠 있다(짓지 않는다).
require_running
wait_ready
log "이미지 확인(짓지 않는다)"
require_images running > "$OUT/image-check.txt"

# 2. 설정 기록 — 바꾼 것과 같게 둔 것. 떠 있는 값(/settings, pg_settings)과 조건을 견준다.
git_commit=$(git rev-parse HEAD 2>/dev/null) || git_commit=모름
if git_status=$(git status --porcelain 2>/dev/null); then [[ -z $git_status ]] && git_dirty=no || git_dirty=yes; else git_dirty=모름; git_status=""; fi
limits() { docker inspect --format '{{.HostConfig.NanoCpus}} {{.HostConfig.Memory}}' "$("${COMPOSE[@]}" ps -q "$1")"; }
compose_json=$("${COMPOSE[@]}" config --format json) || die "compose.yaml을 읽지 못했다(docker compose config)"
app_limits=$(limits app) || die "앱 컨테이너의 자원 제한을 읽지 못했다"
db_limits=$(limits postgres) || die "DB 컨테이너의 자원 제한을 읽지 못했다"
read -r app_nanocpus app_mem <<< "$app_limits"
read -r db_nanocpus db_mem <<< "$db_limits"
table_rows=$(psql_lab "select count(*) from orders") || die "주문 표를 읽지 못했다 — scripts/load-data.sh"
[[ $table_rows == "$DATA_ROWS" ]] || die "주문 표의 행 수가 $table_rows 다(정한 것 $DATA_ROWS) — scripts/load-data.sh"
table_bytes=$(psql_lab "select pg_relation_size('orders') || ' ' || pg_total_relation_size('orders')") || die "표의 크기를 읽지 못했다"
# 데이터의 내용: 느린 조회의 조건 값인 행 수, 기본키 밖의 인덱스가 없음, 느린 조회의 계획이 전체 훑기.
slow_rows_expected=$((DATA_ROWS / DATA_CUSTOMERS)) # load-data.sh가 고객마다 같은 수의 행을 넣는다
slow_rows=$(psql_lab "select count(*) from orders where lower(customer_email) = lower('$SLOW_EMAIL')") || die "느린 조회의 조건 값인 행을 세지 못했다"
[[ $slow_rows == "$slow_rows_expected" ]] || die "느린 조회의 조건 값($SLOW_EMAIL)인 행이 ${slow_rows}건이다(정한 것 $slow_rows_expected) — scripts/load-data.sh"
extra_indexes=$(psql_lab "select coalesce(string_agg(indexrelid::regclass::text, ' ' order by indexrelid), '') from pg_index where indrelid = 'orders'::regclass and not indisprimary") \
  || die "orders의 인덱스를 읽지 못했다"
[[ -z $extra_indexes ]] || die "orders에 기본키 밖의 인덱스가 있다($extra_indexes) — 느린 조회가 전체를 훑지 않을 수 있다(scripts/load-data.sh)"
# 계획은 구조로 본다(EXPLAIN의 JSON 노드): orders를 읽는 노드가 Seq Scan 하나뿐이고, 인덱스를 쓰는 노드(Index Scan,
# Index Only Scan, Bitmap Index Scan, Bitmap Heap Scan)와 병렬 노드(Gather류, Parallel Aware)가 없을 때만 통과.
plan_json=$(psql_lab "explain (format json, costs off) select count(*) from orders where lower(customer_email) = lower('$SLOW_EMAIL')") \
  || die "느린 조회의 실행 계획을 읽지 못했다"
slow_plan=$(jq -r '[.. | objects | select(has("Node Type"))]
  | map(.["Node Type"] + (if .["Relation Name"] then " on " + .["Relation Name"] else "" end) + (if .["Parallel Aware"] then " (parallel)" else "" end))
  | join(" > ")' <<< "$plan_json") && [[ -n $slow_plan ]] || die "느린 조회의 실행 계획(JSON)을 읽지 못했다: $plan_json"
plan_ok=$(jq -r '[.. | objects | select(has("Node Type"))] as $n
  | ([$n[] | select(.["Relation Name"] == "orders") | .["Node Type"]] == ["Seq Scan"])
    and ([$n[] | select(.["Node Type"] | IN("Index Scan", "Index Only Scan", "Bitmap Index Scan", "Bitmap Heap Scan", "Gather", "Gather Merge"))] | length == 0)
    and ([$n[] | select(.["Parallel Aware"] == true)] | length == 0)' <<< "$plan_json") || die "느린 조회의 실행 계획을 판정하지 못했다"
[[ $plan_ok == true ]] || die "느린 조회의 실행 계획이 orders의 Seq Scan 하나가 아니다: $slow_plan"
{
  echo "scenario=$SCENARIO"
  echo "rep=$REP"
  echo "started_at=$(date -Iseconds)"
  echo "git_commit=$git_commit"
  echo "git_dirty=$git_dirty"
  echo "git_dirty_paths=$(awk '{print $NF}' <<< "$git_status" | paste -sd' ' -)"
  echo "pool_size=$POOL_SIZE"
  echo "pool_connection_timeout_ms=$POOL_CONNECTION_TIMEOUT_MS"
  echo "virtual_threads=$VIRTUAL_THREADS"
  echo "sample_interval_ms=$SAMPLE_INTERVAL_MS"
  echo "rate_per_second=$RATE"
  echo "duration_seconds=$DURATION_SECONDS"
  echo "slow_count=$SLOW_COUNT"
  echo "slow_at_seconds=$SLOW_AT_SECONDS"
  echo "slow_email=$SLOW_EMAIL"
  echo "planned_fast=$PLANNED_FAST"
  echo "k6_max_vus=$MAX_VUS"
  echo "k6_fast_timeout=$FAST_TIMEOUT"
  echo "k6_slow_timeout=$SLOW_TIMEOUT"
  echo "k6_version=${k6_line%%$'\t'*}"
  echo "k6_sha256=${k6_line##*$'\t'}"
  echo "warmup_seconds=$WARMUP_SECONDS"
  echo "settle_timeout_seconds=$SETTLE_TIMEOUT_SECONDS"
  echo "db_sample_interval_seconds=$DB_SAMPLE_INTERVAL"
  echo "expect=$EXPECT"
  echo "table_rows=$table_rows"
  echo "table_bytes_heap_total=$table_bytes"
  echo "slow_email_rows=$slow_rows"
  echo "slow_plan=$slow_plan"
  echo "app_nano_cpus=$app_nanocpus"
  echo "app_memory_bytes=$app_mem"
  echo "db_nano_cpus=$db_nanocpus"
  echo "db_memory_bytes=$db_mem"
  echo "host_nproc=$(nproc)"
  echo "host_mem_total_kb=$(awk '/MemTotal/ {print $2}' /proc/meminfo)"
  echo "host_loadavg_start=$(cat /proc/loadavg)"
} > "$OUT/config.env"
# 이미지: 떠 있는 두 컨테이너의 이미지, 그리고 바탕 이미지(Dockerfile의 FROM — 짓기·실행에 쓴 것)와 postgres(compose.yaml)의 다이제스트.
# 다이제스트는 지금 이 컴퓨터에 있는 그 태그의 것이다(코드 해시에는 넣지 않는다).
"${COMPOSE[@]}" images app postgres > "$OUT/images.txt" || die "컨테이너의 이미지를 읽지 못했다"
base_images=$(awk 'toupper($1) == "FROM" { if (!($2 in stage)) print $2; if (toupper($3) == "AS") stage[$4] = 1 }' Dockerfile | sort -u) \
  && [[ -n $base_images ]] || die "Dockerfile에서 바탕 이미지를 읽지 못했다"
pg_image=$(jq -r '.services.postgres.image // empty' <<< "$compose_json") && [[ -n $pg_image ]] || die "compose.yaml에서 postgres 이미지를 읽지 못했다"
for img in $base_images $pg_image; do
  digest=$(docker image inspect --format '{{index .RepoDigests 0}}' "$img") || die "이미지 $img 의 다이제스트를 읽지 못했다"
  echo "$img $digest" >> "$OUT/images.txt"
done
curl -sf "$APP_URL/settings" > "$OUT/settings.json" || die "/settings를 받지 못했다"
psql_csv "select name, setting, unit, source from pg_settings order by name" > "$OUT/pg-settings.csv" || die "pg_settings를 읽지 못했다"

# 2-1. 조건이 실제로 걸렸나(떠 있는 객체의 값). 다르면 앱을 이 조건으로 다시 띄운다(scripts/up.sh에 같은 환경 변수).
want() { # <jq 식> <기대 값> <뜻>
  local got
  got=$(jq -r "$1" "$OUT/settings.json") || die "settings.json을 읽지 못했다"
  [[ $got == "$2" ]] || die "$3: 떠 있는 값 $got, 이 실행의 조건 $2 — 앱을 이 조건으로 다시 띄운다(scripts/up.sh)"
}
want .hikari.maximumPoolSize "$POOL_SIZE" "풀 크기"
want .hikari.minimumIdle "$POOL_SIZE" "최소 유휴 연결"
want .hikari.connectionTimeoutMs "$POOL_CONNECTION_TIMEOUT_MS" "연결 대기 상한"
want .tomcat.executorVirtualThreads "$VIRTUAL_THREADS" "스레드 방식"
want .sampler.intervalMs "$SAMPLE_INTERVAL_MS" "풀 표본 간격"
want .jdbcTemplate.sameDataSourceAsDbCall true "JdbcTemplate과 DbCall의 DataSource"

# 2-2. 같게 둘 조건이 떠 있는 값과 같은가. 기대값은 한 곳에서만 읽는다(겹쳐 적지 않는다):
#   컨테이너의 CPU·메모리 제한, PostgreSQL 설정, GC = compose.yaml(docker compose config) · 앱의 명시한 값 = application.yml.
# 컨테이너 자원: compose.yaml의 cpus·mem_limit = Docker가 읽은 NanoCpus·Memory.
want_limits() { # <서비스> <떠 있는 NanoCpus> <떠 있는 Memory>
  local cpus mem nano
  cpus=$(jq -r ".services.$1.cpus // empty" <<< "$compose_json"); mem=$(jq -r ".services.$1.mem_limit // empty" <<< "$compose_json")
  [[ -n $cpus && -n $mem ]] || die "compose.yaml에 $1 의 cpus·mem_limit가 없다"
  nano=$(awk -v c="$cpus" 'BEGIN { printf "%.0f", c * 1e9 }')
  [[ $2 == "$nano" && $3 == "$mem" ]] \
    || die "$1 컨테이너의 자원 제한이 compose.yaml과 다르다(떠 있는 NanoCpus $2·Memory $3, compose.yaml cpus $cpus·mem_limit $mem) — 컨테이너를 다시 만든다(scripts/down.sh → up.sh)"
}
want_limits app "$app_nanocpus" "$app_mem"
want_limits postgres "$db_nanocpus" "$db_mem"
# PostgreSQL: compose.yaml의 postgres 명령에 있는 -c <이름>=<값> 모두를 이 DB·역할의 세션에서 읽은 current_setting과 글자 그대로 견준다
# (pg_settings는 데이터베이스·역할에 걸린 값(ALTER DATABASE … SET)으로 명령줄 값을 덮을 수 있다).
pg_wanted=$(jq -r '.services.postgres.command as $c | [range(0; $c | length) as $i | select($c[$i] == "-c") | $c[$i + 1]] | .[]' <<< "$compose_json") \
  && [[ -n $pg_wanted ]] || die "compose.yaml의 postgres 명령에서 -c 설정을 읽지 못했다"
pg_names=$(cut -d= -f1 <<< "$pg_wanted" | sed "s/.*/'&'/" | paste -sd, -)
pg_live=$(psql_lab "select n || '=' || current_setting(n) from unnest(array[$pg_names]) with ordinality as t(n, i) order by i") \
  || die "PostgreSQL 설정을 읽지 못했다"
pg_diff=$(diff <(echo "$pg_wanted") <(echo "$pg_live") | grep '^[<>]' | paste -sd' ' -) || true
[[ -z $pg_diff ]] || die "PostgreSQL 설정이 compose.yaml과 다르다(< compose.yaml, > 떠 있는 값): $pg_diff"
echo "pg_settings_checked=$(wc -l <<< "$pg_wanted")" >> "$OUT/config.env"
# GC: compose.yaml의 앱 JAVA_TOOL_OPTIONS에 있는 -XX:+Use<이름>GC와 떠 있는 GC(GarbageCollectorMXBean의 이름).
# 단순화: G1만 이름 규칙을 안다("G1 "로 시작) — 다른 GC로 견주게 되면 여기에 그 이름 규칙을 더한다.
jto=$(jq -r '.services.app.environment.JAVA_TOOL_OPTIONS // empty' <<< "$compose_json")
[[ $jto =~ -XX:\+Use([A-Za-z0-9]+)GC ]] || die "compose.yaml의 앱 JAVA_TOOL_OPTIONS에 GC(-XX:+Use<이름>GC)가 없다"
gc_wanted=${BASH_REMATCH[1]}
[[ $gc_wanted == G1 ]] || die "GC '$gc_wanted' 의 이름 규칙을 모른다 — scripts/run.sh의 GC 견주기에 더한다"
gc_live=$(jq -r '.runtime.garbageCollectors | if type == "array" and length > 0 then join(",") else error("없음") end' "$OUT/settings.json") \
  || die "settings.json에 runtime.garbageCollectors가 없다"
gc_re='^(,G1 [^,]+)+$'
[[ ,$gc_live =~ $gc_re ]] || die "떠 있는 GC가 compose.yaml의 $gc_wanted 이 아니다($gc_live)"
echo "gc=$gc_live" >> "$OUT/config.env"
# JVM 옵션 전체: compose.yaml의 앱 JAVA_TOOL_OPTIONS(공백으로 나눈 낱낱)와 떠 있는 JVM이 받은 옵션(/settings의
# runtime.inputArguments — RuntimeMXBean)이 같은 목록이어야 한다(차례 무시). 힙 비율(MaxRAMPercentage)도 여기서 본다.
jvm_live=$(jq -r '.runtime.inputArguments | if type == "array" then .[] else error("없음") end' "$OUT/settings.json") \
  || die "settings.json에 runtime.inputArguments가 없다"
jvm_diff=$(diff <(tr ' ' '\n' <<< "$jto" | sed '/^$/d' | LC_ALL=C sort) <(LC_ALL=C sort <<< "$jvm_live") | grep '^[<>]' | paste -sd' ' -) || true
[[ -z $jvm_diff ]] || die "앱의 JVM 옵션이 compose.yaml과 다르다(< compose.yaml의 JAVA_TOOL_OPTIONS, > 떠 있는 JVM): $jvm_diff — scripts/up.sh로 다시 띄운다"
echo "jvm_options=$(paste -sd' ' - <<< "$jvm_live")" >> "$OUT/config.env"
echo "heap_max_bytes=$(jq -r '.runtime.maxMemoryBytes' "$OUT/settings.json")" >> "$OUT/config.env"
# 앱의 명시한 값: application.yml의 잎마다 /settings의 떠 있는 값(아래 표의 jq 경로와 단위). 표에 없는 잎이 생기면 실패한다
# — 견주지 않고 지나가지 않게. ${…}로 환경 변수를 받는 잎은 표에 "조건"(위의 조건 견주기 want가 본다)이나 "-"로 적혀 있어야 한다.
# 견줄 수 없는 잎은 "-"와 까닭. spring.datasource.hikari.data-source-properties.*는 표 없이 hikari.dataSourceProperties의 같은 키.
APP_SETTINGS_MAP='
server.port - 앱이 이 포트로 응답한다(compose의 8091:8080)
spring.threads.virtual.enabled 조건 VIRTUAL_THREADS
spring.datasource.url - 접속 정보(측정 조건이 아니다)
spring.datasource.username - 접속 정보
spring.datasource.password - 접속 정보
spring.datasource.hikari.maximum-pool-size 조건 POOL_SIZE
spring.datasource.hikari.minimum-idle 조건 POOL_SIZE
spring.datasource.hikari.connection-timeout 조건 POOL_CONNECTION_TIMEOUT_MS
pool-lab.sample-interval-ms 조건 SAMPLE_INTERVAL_MS
server.tomcat.threads.max .tomcat.maxThreads
server.tomcat.threads.min-spare .tomcat.minSpareThreads
server.tomcat.threads.max-queue-capacity .tomcat.maxQueueSize
server.tomcat.accept-count .tomcat.acceptCount
server.tomcat.max-connections .tomcat.maxConnections
server.tomcat.connection-timeout .tomcat.connectionTimeoutMs ms
server.tomcat.keep-alive-timeout .tomcat.keepAliveTimeoutMs ms
spring.datasource.hikari.pool-name .hikari.poolName
spring.datasource.hikari.idle-timeout .hikari.idleTimeoutMs
spring.datasource.hikari.max-lifetime .hikari.maxLifetimeMs
spring.datasource.hikari.keepalive-time .hikari.keepaliveTimeMs
spring.datasource.hikari.validation-timeout .hikari.validationTimeoutMs
spring.datasource.hikari.leak-detection-threshold .hikari.leakDetectionThresholdMs
spring.jdbc.template.query-timeout .jdbcTemplate.queryTimeoutSeconds s
management.endpoints.web.exposure.include - 측정 조건이 아니다
'
# application.yml의 잎을 "점.으로.이은.키=값"으로(들여쓰기 2칸, 한 줄 값만 — 이 파일의 꼴). 꼴이 다르면 실패한다.
yml_leaves() {
  awk '
    /^[ \t]*(#.*)?$/ { next }
    {
      line = $0; sub(/[ \t]+#.*$/, "", line)
      match(line, /^ */)
      if (RLENGTH % 2 != 0 || line !~ /^ *[A-Za-z0-9_.-]+:/) { print "application.yml " NR "행을 읽지 못한다: " $0 > "/dev/stderr"; exit 1 }
      depth = RLENGTH / 2; key = line; sub(/^ */, "", key); sub(/:.*$/, "", key)
      val = line; sub(/^[^:]*:[ \t]*/, "", val)
      path[depth] = key; full = path[0]; for (i = 1; i <= depth; i++) full = full "." path[i]
      if (val != "") print full "=" val
    }' app/src/main/resources/application.yml
}
app_leaves=$(yml_leaves) || die "application.yml을 읽지 못했다"
[[ -n $app_leaves ]] || die "application.yml에서 값이 적힌 잎을 하나도 읽지 못했다"
app_checked=0
while IFS='=' read -r key val; do
  [[ -n $key ]] || die "application.yml의 잎을 읽지 못했다(빈 키)"
  if [[ $key == spring.datasource.hikari.data-source-properties.* ]]; then
    path=".hikari.dataSourceProperties[\"${key##*.}\"]"; unit=""
  else
    entry=$(awk -v k="$key" '$1 == k { print $2, $3 }' <<< "$APP_SETTINGS_MAP")
    [[ -n $entry ]] || die "application.yml의 $key 를 견줄 곳이 없다 — scripts/run.sh의 APP_SETTINGS_MAP에 더한다"
    read -r path unit <<< "$entry"
  fi
  if [[ $val == *'${'* ]]; then
    [[ $path == 조건 || $path == - ]] || die "application.yml의 $key 는 환경 변수를 받는데($val) APP_SETTINGS_MAP이 조건이나 -로 적지 않았다"
    continue
  fi
  [[ $path == 조건 ]] && die "application.yml의 $key 는 APP_SETTINGS_MAP에 조건으로 적혔는데 환경 변수를 받지 않는다($val)"
  [[ $path == - ]] && continue
  wanted=$val
  if [[ $val =~ ^([0-9]+)s$ ]]; then
    case $unit in
      ms) wanted=$((BASH_REMATCH[1] * 1000)) ;;
      s) wanted=${BASH_REMATCH[1]} ;;
      *) die "application.yml의 $key ($val)의 단위를 /settings와 맞출 수 없다 — APP_SETTINGS_MAP에 단위를 적는다" ;;
    esac
  fi
  want "$path" "$wanted" "application.yml의 $key"
  app_checked=$((app_checked + 1))
done <<< "$app_leaves"
echo "app_settings_checked=$app_checked" >> "$OUT/config.env"

k6_common=(-e BASE_URL="$APP_URL" -e MAX_VUS="$MAX_VUS" -e FAST_TIMEOUT="$FAST_TIMEOUT" -e SLOW_TIMEOUT="$SLOW_TIMEOUT"
  -e ROWS="$DATA_ROWS" -e SLOW_EMAIL="$SLOW_EMAIL")

# 3. 워밍업: 빠른 조회 RATE/s × WARMUP_SECONDS, 1초에 느린 조회 1건(JVM과 표의 페이지를 데운다). 모두 200이 아니면 멈춘다.
log "워밍업 ${RATE}/s × ${WARMUP_SECONDS}s + 느린 조회 1건"
"$K6_BIN" run -q "${k6_common[@]}" -e RUN_ID="warmup-${NAME}" -e RATE="$RATE" -e DURATION_SECONDS="$WARMUP_SECONDS" \
  -e SLOW_COUNT=1 -e SLOW_AT_SECONDS=1 --log-output=file="$OUT/warmup-k6-log.txt" --log-format=raw load/pool.js \
  > "$OUT/warmup-k6-stdout.txt" 2>&1 || die "워밍업 k6가 실패했다 — $OUT/warmup-k6-stdout.txt"
warm_sent=$(grep -c '^{"type":"answer"' "$OUT/warmup-k6-log.txt" || true)
warm_ok=$(grep -c '"status":200,' "$OUT/warmup-k6-log.txt" || true)
echo "warmup=${warm_ok}/${warm_sent} 200" >> "$OUT/config.env"
[[ $warm_sent -gt $((RATE * WARMUP_SECONDS)) && $warm_sent == "$warm_ok" ]] || die "워밍업: ${warm_sent}건 가운데 200이 ${warm_ok}건"
wait_drained "$SETTLE_TIMEOUT_SECONDS" > /dev/null

# 4. 기록 비우기: 앱의 시각 기록·풀 표본, pg_stat_statements
log "기록 비우기"
curl -sf -X DELETE "$APP_URL/records" > /dev/null || die "DELETE /records 실패"
psql_lab "select pg_stat_statements_reset()" > /dev/null || die "pg_stat_statements_reset() 실패"
left=$(curl -sf "$APP_URL/timings") || die "/timings를 받지 못했다"
[[ $left == "[]" ]] || die "비운 뒤에도 시각 기록이 남았다"

# 5. 부하. DB 표본은 psql 한 세션이 \watch로 정한 수만큼 뜨고 스스로 끝난다(부하 시간 + 여유 10초).
#    앱의 연결만 센다(application_name = pgjdbc 기본 'PostgreSQL JDBC Driver' — 이 표본 세션과 실행 스크립트의 psql은 빠진다).
db_samples=$(awk -v d="$DURATION_SECONDS" -v i="$DB_SAMPLE_INTERVAL" 'BEGIN { printf "%d", (d + 10) / i }')
DB_SAMPLER_APP=pool-lab-db-sampler # 표본 세션의 application_name — 끝낼 때 이 이름으로 찾는다(세는 연결에는 들지 않는다)
db_sampler_deadline=$(( $(date +%s) + $(awk -v d="$DURATION_SECONDS" 'BEGIN { printf "%d", d + 10 }') + 20 )) # 표본 시간 + 여유 20초
# 표본 psql을 끝내고 끝났는지 확인한다: 컨테이너 안의 세션(클라이언트를 죽여도 남는다)을 끝내고, 클라이언트가 끝나기를 기다린다(최대 10초).
stop_db_sampler() {
  local _ left
  for _ in $(seq 1 100); do
    psql_lab "select pg_terminate_backend(pid) from pg_stat_activity where application_name = '$DB_SAMPLER_APP'" > /dev/null || true
    kill "$db_pid" 2> /dev/null || true
    left=$(psql_lab "select count(*) from pg_stat_activity where application_name = '$DB_SAMPLER_APP'") || left=모름
    ! kill -0 "$db_pid" 2> /dev/null && [[ $left == 0 ]] && { wait "$db_pid" 2> /dev/null || true; return 0; }
    sleep 0.1
  done
  return 1
}
"${COMPOSE[@]}" exec -T -e PGAPPNAME="$DB_SAMPLER_APP" postgres psql -U lab -d lab -v ON_ERROR_STOP=1 -qAt -F, > "$OUT/db-activity.body" 2> "$OUT/db-activity.err" <<SQL &
select (extract(epoch from clock_timestamp()) * 1000)::bigint,
       count(*) filter (where state = 'active'),
       count(*) filter (where state = 'idle'),
       count(*) filter (where state like 'idle in transaction%'),
       count(*)
from pg_stat_activity
where backend_type = 'client backend' and datname = 'lab' and application_name = 'PostgreSQL JDBC Driver'
\watch i=${DB_SAMPLE_INTERVAL} c=${db_samples}
SQL
db_pid=$!
# 첫 DB 표본 줄이 나온 뒤에 부하를 시작한다 — DB 표본이 부하의 처음을 덮게(분석기가 덮는지 검사한다. 최대 5초).
for _ in $(seq 1 50); do
  [[ -s $OUT/db-activity.body ]] && break
  kill -0 "$db_pid" 2> /dev/null || break
  sleep 0.1
done
if [[ ! -s $OUT/db-activity.body ]]; then
  stop_db_sampler || die "DB 표본의 첫 줄이 5초 안에 나오지 않았고, 표본 psql을 끝내지 못했다 — 컨테이너 안의 '$DB_SAMPLER_APP' 세션을 확인한다"
  die "DB 표본의 첫 줄이 5초 안에 나오지 않았다(표본 psql은 끝냈다) — $OUT/db-activity.err"
fi
log "부하: 빠른 조회 ${RATE}/s × ${DURATION_SECONDS}s, 느린 조회 ${SLOW_COUNT}건 @${SLOW_AT_SECONDS}s"
set +e
"$K6_BIN" run "${k6_common[@]}" -e RUN_ID="$NAME" -e RATE="$RATE" -e DURATION_SECONDS="$DURATION_SECONDS" \
  -e SLOW_COUNT="$SLOW_COUNT" -e SLOW_AT_SECONDS="$SLOW_AT_SECONDS" \
  --log-output=file="$OUT/k6-log.txt" --log-format=raw --summary-export="$OUT/k6-summary.json" load/pool.js > "$OUT/k6-stdout.txt" 2>&1
k6_rc=$?
# 표본 psql은 정한 수를 뜨고 스스로 끝난다. 정한 때(표본 시간 + 20초)를 넘기면 끝내고 실패한다.
while kill -0 "$db_pid" 2> /dev/null && (($(date +%s) < db_sampler_deadline)); do sleep 0.2; done
if kill -0 "$db_pid" 2> /dev/null; then
  stop_db_sampler || die "DB 표본 psql이 정한 때 안에 끝나지 않았고 끝내지도 못했다 — 컨테이너 안의 '$DB_SAMPLER_APP' 세션을 확인한다"
  die "DB 표본 psql이 정한 때 안에 끝나지 않아 끝냈다 — $OUT/db-activity.err"
fi
wait "$db_pid"
db_rc=$?
set -e
((k6_rc == 0)) || die "k6가 실패했다(종료 코드 $k6_rc) — $OUT/k6-stdout.txt"
((db_rc == 0)) || die "DB 표본 psql이 실패했다(종료 코드 $db_rc) — $OUT/db-activity.err"
db_lines=$(grep -v '^$' "$OUT/db-activity.body") || die "DB 표본이 비었다 — $OUT/db-activity.body"
printf 'at_ms,active,idle,idle_in_transaction,total\n%s\n' "$db_lines" > "$OUT/db-activity.csv"
rm -f "$OUT/db-activity.body"
[[ -s $OUT/db-activity.err ]] || rm -f "$OUT/db-activity.err"
grep '^{"type":"answer"' "$OUT/k6-log.txt" > "$OUT/answers.jsonl" || die "정답 줄이 하나도 없다 — $OUT/k6-log.txt"
# k6가 VU가 모자라 보내지 못한 반복(dropped_iterations). 0이면 요약에 지표가 아예 없다.
grep -q '"dropped_iterations"' "$OUT/k6-summary.json" && die "k6가 보내지 못한 반복이 있다 — $OUT/k6-summary.json"
# 시작한 반복마다 정답 한 줄이어야 한다(k6 요약의 iterations). 빠른 조회는 RATE × DURATION_SECONDS건이거나 1건 더 —
# k6 v2.4.0의 constant-arrival-rate가 끝 경계(30.000s)에 반복 하나를 더 시작하기도 한다(같은 조건에서 600과 601을 모두 봤다 — ADR-000 4절).
answers=$(wc -l < "$OUT/answers.jsonl")
iterations=$(jq -r '.metrics.iterations.count' "$OUT/k6-summary.json") || die "k6 요약에서 iterations를 읽지 못했다"
echo "k6_iterations=$iterations" >> "$OUT/config.env"
[[ $answers == "$iterations" ]] || die "정답 줄이 ${answers}개다(k6가 시작한 반복 $iterations)"
fast_answers=$(grep -c '"endpoint":"fast"' "$OUT/answers.jsonl" || true)
slow_answers=$(grep -c '"endpoint":"slow"' "$OUT/answers.jsonl" || true)
[[ $slow_answers == "$SLOW_COUNT" ]] || die "느린 조회의 정답이 ${slow_answers}건이다(계획 $SLOW_COUNT)"
((fast_answers == PLANNED_FAST || fast_answers == PLANNED_FAST + 1)) || die "빠른 조회의 정답이 ${fast_answers}건이다(계획 $PLANNED_FAST 또는 +1)"

# 6. 가라앉기: 앱 안에서 아직 도는 요청(k6가 먼저 끊은 것 포함)이 0이 될 때까지.
log "가라앉기 — 처리 중인 요청이 0이 될 때까지(최대 ${SETTLE_TIMEOUT_SECONDS}s)"
settled_ms=$(wait_drained "$SETTLE_TIMEOUT_SECONDS")
echo "settled_after_ms=$settled_ms" >> "$OUT/config.env"
require_running

# 7. 내보내기: 요청별 시각 기록, 풀 표본, pg_stat_statements
curl -sf "$APP_URL/timings" > "$OUT/timings.json" || die "/timings를 받지 못했다"
curl -sf "$APP_URL/samples" > "$OUT/samples.json" || die "/samples를 받지 못했다"
psql_csv "select s.queryid, s.calls, s.total_exec_time, s.mean_exec_time, s.max_exec_time, s.rows, s.shared_blks_hit, s.shared_blks_read, s.query
  from pg_stat_statements s join pg_database d on d.oid = s.dbid where d.datname = 'lab' order by s.total_exec_time desc" > "$OUT/db/pg-stat-statements.csv" \
  || die "pg_stat_statements를 읽지 못했다"
echo "host_loadavg_end=$(cat /proc/loadavg)" >> "$OUT/config.env"

# 8. 분석(컨테이너 안). 분석 직전에 이미지를 한 번 더 확인한다(짓지 않는다).
args=(--run "/runs/${NAME}")
if [[ $EXPECT != none ]]; then
  cp "$EXPECT" "$OUT/expect.json"
  args+=(--expect "/runs/${NAME}/expect.json")
fi
require_images running > /dev/null
set +e
"${COMPOSE[@]}" run --rm --no-deps --user "$(id -u):$(id -g)" analyzer "${args[@]}" > "$OUT/analyzer-stdout.txt"
rc=$?
set -e
grep -E '^(판정|  - )' "$OUT/analyzer-stdout.txt" >&2 || true
log "기록: $OUT (분석 종료 코드 $rc)"
exit "$rc"
