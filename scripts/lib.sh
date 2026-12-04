# scripts/*.sh 가 source 한다. 이 프로젝트의 compose 파일과 프로젝트 이름으로만 Docker를 다룬다.
APP_PORT=8091 # 앱의 호스트 포트. DB는 호스트에 열지 않는다(통신 실험의 8081~8083과 겹치지 않게 — ADR-000 2절)
APP_URL=http://localhost:${APP_PORT}
DATA_ROWS=3000000 # 주문 표의 행 수 — 모든 실행에 같다(scripts/load-data.sh가 넣고 scripts/run.sh가 센다). 고른 까닭: ADR-000 2절
DATA_CUSTOMERS=100000 # 고객 수 — 행이 고객마다 DATA_ROWS / DATA_CUSTOMERS개(scripts/load-data.sh가 넣고 scripts/run.sh가 느린 조회의 조건 값으로 센다)
COMPOSE=(docker compose -f compose.yaml -p connection-pool-lab)

# k6: 판 줄 전체와 바이너리의 sha256을 이 값과 견준다(다르면 실패 — docs/dependencies.md 7절).
K6_REQUIRED_VERSION_LINE="k6 v2.4.0 (commit/dd9395906d, go1.26.11, linux/amd64)"
K6_SHA256=e24c0e749aa5f72ef9bcbf59d137188bb30e0ccd15d7aa4aeac35bda17ce603e

log() { echo "[$(date +%H:%M:%S)] $*" >&2; }
die() { echo "실패: $*" >&2; exit 1; }

# 코드 해시 — 이미지에 들어가는 파일(빌드 입력)만으로 센다: Dockerfile, .dockerignore, 그리고 Dockerfile이 빌드 문맥에서
# COPY 하는 원본(--from 없는 COPY의 마지막 인자 앞 모두) 아래의 파일 가운데 build 폴더 밖의 것.
# docs/·runs/·scripts/·load/·compose.yaml은 들지 않는다(이미지에 들어가지 않는다 — compose.yaml의 build: 절을 바꾸면 FORCE=yes scripts/build.sh).
# 값 = 파일마다 "sha256  경로" 줄(경로의 C 차례)을 모은 것의 sha256. 경로와 내용만 본다(권한·시각은 보지 않는다).
# 단순화: Dockerfile의 COPY를 한 줄 꼴로만 읽는다 — ADD, 줄 끝이 \인 COPY, JSON 꼴, 원본의 와일드카드, 원본 아래의 심볼릭 링크를
# 만나면 실패한다. 그런 것을 쓰게 되면 여기를 고친다.
# 실패를 단계마다 직접 잡는다 — set -e에 기대지 않는다(`x=$(code_hash) || die` 꼴로 부르면 bash가 함수 안의 set -e를 끈다).
# 그래서 부르는 셸의 set 옵션과 상관없이 단계 하나라도 실패하면 0이 아닌 종료 코드와 빈 표준 출력이다.
code_hash() (
  set -u
  out=$(awk '
    /^[ \t]*#/ { next }
    cont { cont = /\\[ \t]*$/; next }
    { cont = /\\[ \t]*$/; op = toupper($1) }
    op == "ADD" { print "Dockerfile " NR "행: ADD는 읽지 못한다(COPY로 쓴다)" > "/dev/stderr"; exit 1 }
    op != "COPY" || /--from=/ { next }
    cont { print "Dockerfile " NR "행: 줄 끝이 \\인 COPY는 읽지 못한다" > "/dev/stderr"; exit 1 }
    {
      n = 0
      for (i = 2; i < NF; i++) {
        if ($i ~ /^--/) continue
        if (n++ == 0 && $i ~ /^\[/) { print "Dockerfile " NR "행: JSON 꼴 COPY는 읽지 못한다" > "/dev/stderr"; exit 1 }
        if ($i ~ /[*?[]/) { print "Dockerfile " NR "행: 와일드카드가 든 COPY 원본은 읽지 못한다" > "/dev/stderr"; exit 1 }
        print $i
      }
    }' Dockerfile) || exit 1
  [[ -n $out ]] || { echo "Dockerfile에서 COPY의 원본을 찾지 못했다" >&2; exit 1; }
  mapfile -t srcs <<< "$out" || exit 1
  grep -qsxF '**/build' .dockerignore || { echo ".dockerignore가 없거나 **/build 줄이 없다(코드 해시는 build 폴더를 빼고 세므로 이미지 문맥과 어긋난다)" >&2; exit 1; }
  links=$(find "${srcs[@]}" -name build -prune -o -type l -print) || { echo "COPY 원본을 읽지 못했다(find)" >&2; exit 1; }
  [[ -z $links ]] || { echo "COPY 원본 아래에 심볼릭 링크가 있다: ${links%%$'\n'*}" >&2; exit 1; }
  found=$(find "${srcs[@]}" -name build -prune -o -type f -print) || { echo "COPY 원본을 읽지 못했다(find)" >&2; exit 1; }
  files=$(LC_ALL=C sort -u <<< $'Dockerfile\n.dockerignore\n'"$found") || exit 1
  sums=$(xargs -d '\n' sha256sum -- <<< "$files") || { echo "파일의 sha256을 세지 못했다" >&2; exit 1; }
  total=$(sha256sum <<< "$sums") || exit 1
  [[ ${total%% *} =~ ^[0-9a-f]{64}$ ]] || { echo "코드 해시의 꼴이 틀렸다: $total" >&2; exit 1; }
  echo "${total%% *}"
)

# 이미지가 지금 코드로 지어졌나 — 짓지 않고 표지만 본다(짓기는 scripts/build.sh 하나).
# 앱과 분석기의 이미지마다 표지 IMAGE_LABEL = 지금 코드의 code_hash. $1 = running 이면 떠 있는 앱 컨테이너가 그 이미지(같은 id)인지도 본다.
# 확인한 것을 표준 출력에 낸다(code_hash=, <이미지>_image=<id>). 어긋나거나 확인할 수 없으면 실패.
IMAGE_LABEL=connection-pool-lab.code-hash
require_images() {
  local hash svc out id label cid running
  hash=$(code_hash) || die "코드 해시를 계산하지 못했다"
  echo "code_hash=$hash"
  for svc in app analyzer; do
    out=$(docker image inspect --format "{{.Id}} {{index .Config.Labels \"$IMAGE_LABEL\"}}" "connection-pool-lab-$svc" 2>&1) \
      || die "$svc 이미지를 읽지 못했다(${out##*$'\n'}) — scripts/build.sh 로 짓는다"
    read -r id label <<< "$out"
    [[ $id == sha256:* ]] || die "$svc 이미지의 id를 읽지 못했다($out) — scripts/build.sh 로 짓는다"
    [[ -n $label && $label != '<no value>' ]] || die "$svc 이미지에 코드 해시 표지($IMAGE_LABEL)가 없다 — scripts/build.sh 로 다시 짓는다"
    [[ $label == "$hash" ]] || die "$svc 이미지가 지금 코드로 지어지지 않았다(표지 $label, 지금 코드 $hash) — scripts/build.sh 로 다시 짓는다"
    if [[ ${1:-} == running && $svc == app ]]; then
      cid=$("${COMPOSE[@]}" ps -q app) && [[ -n $cid ]] || die "app 컨테이너를 찾지 못했다(docker compose ps)"
      running=$(docker inspect --format '{{.Image}}' "$cid") || die "app 컨테이너의 이미지를 읽지 못했다"
      [[ $running == "$id" ]] || die "app 이 표지를 확인한 이미지($id)로 떠 있지 않다(떠 있는 것 $running) — scripts/up.sh 를 다시 돌린다"
    fi
    echo "${svc}_image=$id"
  done
}

# 이 프로젝트의 DB에 SQL 하나. ON_ERROR_STOP으로 SQL 오류를 종료 코드로 드러낸다.
psql_lab() {
  "${COMPOSE[@]}" exec -T postgres psql -U lab -d lab -v ON_ERROR_STOP=1 -qAt -c "$1"
}
# 질의 결과를 CSV(머리 줄 포함)로.
psql_csv() {
  "${COMPOSE[@]}" exec -T postgres psql -U lab -d lab -v ON_ERROR_STOP=1 -q -c "\\copy ($1) to stdout with (format csv, header)"
}

# 앱이 준비됐나: /actuator/health가 HTTP 200이고 최상위 status가 UP(본문이 {"status":"UP"} 이거나 ,"status":"UP"} 로 끝남 —
# Jackson 3은 키를 사전순으로 내므로 최상위 객체의 마지막 키가 status다). 최대 120초. 못 뜨면 실패.
wait_ready() {
  local out code body
  for _ in $(seq 1 60); do
    out=$(curl -s --max-time 2 -w '\n%{http_code}' "$APP_URL/actuator/health" || true)
    code=${out##*$'\n'}
    body=${out%$'\n'*}
    [[ $code == 200 && ( $body == *',"status":"UP"}' || $body == '{"status":"UP"}' ) ]] && return 0
    sleep 2
  done
  "${COMPOSE[@]}" ps -a >&2
  die "앱이 120초 안에 UP이 되지 않았다"
}

# 두 컨테이너(postgres, app)가 모두 running인지. 하나라도 죽었으면 실패.
require_running() {
  local running
  running=$("${COMPOSE[@]}" ps --status running --services) || die "컨테이너의 상태를 읽지 못했다(docker compose ps)"
  running=$(sort <<< "$running" | sed '/^$/d' | tr '\n' ' ')
  [[ $running == "app postgres " ]] || { "${COMPOSE[@]}" ps -a >&2; die "떠 있어야 할 컨테이너가 없다 (running: ${running:-없음})"; }
}

# 부하가 끝난 뒤 앱의 처리 중인 요청 수(GET /inflight)가 0이 될 때까지 기다린다. $1초 안에 0이 되지 않으면 실패 —
# 아직 끝나지 않은 요청의 시각 기록을 빠뜨린 채 내보내지 않게. 기다린 시간(ms)을 표준 출력에 낸다.
wait_drained() {
  local timeout_s=$1 start now body n
  start=$(date +%s%N)
  while true; do
    body=$(curl -sf --max-time 2 "$APP_URL/inflight") || die "앱의 /inflight를 읽지 못했다"
    n=$(sed -n 's/^{"inflight":\([0-9][0-9]*\)}$/\1/p' <<< "$body")
    [[ -n $n ]] || die "/inflight 응답이 꼴에 맞지 않는다: $body"
    now=$(date +%s%N)
    [[ $n == 0 ]] && { echo $(((now - start) / 1000000)); return 0; }
    (((now - start) / 1000000000 >= timeout_s)) && die "가라앉기 ${timeout_s}s 안에 처리 중인 요청이 0이 되지 않았다(inflight=$n)"
    sleep 0.2
  done
}

# k6가 정한 판·바이너리인지. 맞으면 표준 출력에 "<판 줄>\t<sha256>".
require_k6() {
  local path sha ver
  path=$(command -v "${K6:-k6}") || die "k6(${K6:-k6})를 찾지 못했다"
  sha=$(sha256sum "$(readlink -f "$path")") || die "k6($path)의 sha256을 읽지 못했다"
  sha=${sha%% *}
  [[ $sha == "$K6_SHA256" ]] || die "k6 바이너리가 정한 것이 아니다($path: sha256 $sha, 정한 것 $K6_SHA256)"
  ver=$("$path" version 2>&1 | head -1) || die "k6를 부르지 못했다"
  [[ $ver == "$K6_REQUIRED_VERSION_LINE" ]] || die "k6 판이 정한 것이 아니다('$ver', 정한 것 '$K6_REQUIRED_VERSION_LINE')"
  printf '%s\t%s\n' "$ver" "$sha"
}
