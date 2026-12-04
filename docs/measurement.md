# 측정 도구 — 기록의 꼴, 지표의 정의, 판정 규칙

> 이 문서만 보고 분석기(`analyzer/`)의 테스트를 쓸 수 있게 적는다. 코드와 이 문서가 다르면 이 문서가 계약이다(코드를 고친다).
> 흐름: 앱이 요청마다 시각 기록 한 줄과 풀 표본을 메모리에 남긴다 → k6 스크립트(`load/pool.js`)가 요청마다 정답 한 줄을 남긴다 →
> 실행 스크립트(`scripts/run.sh`)가 둘과 DB 표본·설정을 실행 폴더에 모은다 → 분석기가 지표를 내고 기대 파일과 견준다.
> 값을 고른 까닭(행 수, 부하, 기대의 허용 오차)은 `docs/adr/ADR-000-baseline.md`.

## 0. 요청 한 건이 남기는 것

앱의 두 끝점은 모두 한 곳(`app/…/DbCall.kt`)을 거친다. 그곳이 연결을 풀에서 얻고, 얻은 연결로 쿼리를 돌리고, 연결을 돌려준 뒤 시각 기록 한 줄을 남긴다. 어떤 경로로 끝나도(연결 실패, 연결을 스레드에 묶기·쿼리·연결 돌려주기의 예외, JVM의 `Error`) 한 줄을 남긴다 — `Error`는 기록한 뒤 다시 던진다(응답은 Spring의 500).

| 끝점 | 이름(`endpoint`) | 쿼리 |
|---|---|---|
| `GET /orders/{id}` | `fast` | 기본키로 한 행 |
| `GET /orders/count-by-email?email=` | `slow` | `select count(*) from orders where lower(customer_email) = lower(:email)` — 인덱스가 없어 전체를 훑는다 |

- 두 끝점 모두 머리 `X-Request-Id`(부하 도구가 만든 id)가 없거나 비면 400이고 **시각 기록을 남기지 않는다**.
- 응답: 결과가 `ok`면 200(빠른 조회에서 행이 없으면 404 — 데이터상 생기지 않는다), `acquire-timeout`·`acquire-error`면 503, `query-error`면 500.

시각은 모두 **벽시계의 시각**이다(앱 μs, k6·표본 ms). 앱, k6, PostgreSQL이 한 컴퓨터의 같은 시계를 쓴다. 앱은 **기준을 한 번만** 잡는다: 기준을 잡을 때 벽시계(μs)와 단조 시계(`System.nanoTime`)를 함께 읽고, 앱이 내는 시각(시각 기록의 칸 전부, 풀 표본의 `atMs`)은 모두 "기준 벽시계 + 단조 시계의 경과"다. 기준은 앱이 뜰 때 한 번, 그리고 `DELETE /records`(실행의 시작)마다 다시 잡는다. 그래서 한 실행 안에서 앱이 낸 시각끼리의 차(한 요청 안의 대기·쿼리 시간, 서로 다른 요청끼리의 차, 요청과 풀 표본의 차)는 그 사이에 벽시계가 옮겨져도(NTP 등) 흔들리지 않는다. **한계**: k6의 `sentAtMs`·`elapsedMs`와 DB 표본의 `at_ms`는 각자 그때의 벽시계를 읽는다 — 앱의 시각과 이것들을 견주는 것(표본이 부하를 덮는지, 짝 없는 기록 밖의 정답–기록 시각 비교)은 두 시계 사이의 비교라, 실행 중에 벽시계가 옮겨지면 그만큼 어긋난다(8절).

## 1. 앱의 측정 기록 — 끝점

| 끝점 | 내용 |
|---|---|
| `GET /timings` | 시각 기록의 JSON 배열(기록된 차례). 원소의 꼴은 2-2절 |
| `GET /samples` | 풀 표본 `{"intervalMs": n, "overflow": 불, "samples": [...]}`(2-3절) |
| `DELETE /records` | 시각 기록과 풀 표본을 비우고 시계의 기준을 다시 잡는다(204). 그때 처리 중이던 요청의 기록은 비운 뒤의 기록에 남고, 그 요청이 시작한 때의 옛 기준으로 시각을 낸다(한 기록 안의 칸은 늘 한 기준) — 실행 스크립트는 처리 중인 요청이 0이 된 뒤에 비우고, 비운 뒤 기록이 비었는지 본다(7절) |
| `GET /inflight` | `{"inflight": n}` — `DbCall` 안에 든 요청 수. 0이면 그때까지 든 요청의 시각 기록이 모두 남았다 |
| `GET /settings` | 떠 있는 설정(6절의 `settings.json`) |

시각 기록과 표본은 메모리에만 있다 — 앱이 다시 뜨면 사라진다. 풀 표본은 Tomcat 밖의 데몬 스레드 하나가 `intervalMs`(기본 50)마다 `HikariPoolMXBean`에서 뜬다(요청 스레드가 모두 묶여도 계속 뜬다). 상한 100,000개를 넘으면 더 쌓지 않고 `overflow`를 `true`로 둔다.

## 2. 분석기의 입력 — 실행 폴더의 다섯 파일

분석기는 `--run`으로 받은 폴더에서 아래 다섯을 읽는다. 다른 파일은 읽지 않는다.

### 2-1. `answers.jsonl` — 정답(k6)

한 줄에 JSON 객체 하나. 빈 줄(공백뿐인 줄 포함)은 건너뛴다. 모르는 칸은 무시한다.

| 칸 | 꼴 | 뜻 |
|---|---|---|
| `type` | 문자열 `"answer"` | 다른 값이면 입력 오류 |
| `requestId` | 비지 않은 문자열 | 부하 도구가 만든 id(`<RUN_ID>-fast-<n>`, `<RUN_ID>-slow-<n>`) |
| `endpoint` | `"fast"` · `"slow"` | |
| `sentAtMs` | 0 이상의 JSON 정수 | 보내기 직전의 벽시계 ms |
| `status` | 0~999의 JSON 정수 | HTTP 상태. **0 = 응답을 받지 못함**(k6의 요청 타임아웃 등) |
| `elapsedMs` | 0 이상의 수(정수 또는 소수) | k6가 잰 요청 시간 ms(blocked + connecting + tls_handshaking + sending + waiting + receiving). `status`가 0이거나 그 합이 0 이하면 보낸 때부터의 벽시계 차 |
| `errorCode` | 0 이상의 JSON 정수 | k6의 `error_code`(예: 1050 = 요청 타임아웃). k6가 오류 코드를 주지 않으면 `load/pool.js`가 0을 적는다 — 그래서 이 칸은 늘 있다. **칸이 없으면 입력 오류**(다른 칸과 같다 — 3절) |

"JSON 정수" = 소수점·지수 없이 쓴 수(`1.0`은 정수가 아니다). `null`은 어느 칸에서든 꼴이 틀린 것이다.

### 2-2. `timings.json` — 요청별 시각 기록(앱 `GET /timings`)

JSON 배열(비어도 된다). 원소 = `DbCall`을 거친 요청 하나. 모르는 칸은 무시한다.

| 칸 | 꼴 | 뜻 |
|---|---|---|
| `requestId` | 비지 않은 문자열 | 받은 `X-Request-Id` |
| `endpoint` | `"fast"` · `"slow"` | |
| `startUs` | 0 이상의 JSON 정수(μs) | 요청이 컨트롤러에 든 때(Tomcat의 큐에서 기다린 시간은 들지 않는다). 이 칸과 아래 시각들은 모두 실행의 기준 벽시계 + 단조 시계의 경과(0절) |
| `acquireStartUs` | 같음 | 풀에 연결을 달라고 한 때 |
| `acquireEndUs` | 같음 | 연결을 받은 때, 또는 받지 못하고 실패한 때 |
| `queryStartUs` · `queryEndUs` | 같음, 또는 `null`(칸이 없어도 `null`) | 쿼리를 시작한 때(받은 연결을 스레드에 묶기 직전 — 묶기는 1μs 아래)와 끝난 때(실패로 끝나도 끝난 때, 연결을 돌려주기 전). 연결을 받지 못했으면 둘 다 `null` |
| `endUs` | 같음 | 연결을 돌려준 뒤(연결을 받지 못했으면 실패한 뒤) |
| `result` | 아래 넷 가운데 하나 | |
| `errorClass` | 비지 않은 문자열, 또는 `null`(칸이 없어도 `null`) | 실패한 요청에서 잡은 예외의 클래스 이름(패키지 포함, 예: `java.sql.SQLTransientConnectionException`). `result`가 `ok`면 `null`, 아니면 문자열(꼭 있다) |
| `sqlState` | 같음 | 그 예외와 cause 사슬에서 처음 만나는 `null`이 아닌 SQLState(예: `57014` = 쿼리 취소). `result`가 `ok`면 `null`, 아니면 문자열 또는 `null`(사슬에 SQLState가 없음) |

| `result` | 뜻 | `queryStartUs`·`queryEndUs` |
|---|---|---|
| `ok` | 쿼리까지 성공 | 둘 다 있다 |
| `acquire-timeout` | 풀의 연결 대기 상한(`connectionTimeout`) 안에 연결을 받지 못함(Hikari의 `SQLTransientConnectionException`) | 둘 다 `null` |
| `acquire-error` | 연결을 받지 못한 다른 실패(그 밖의 예외 — `Error` 포함) | 둘 다 `null` |
| `query-error` | 연결은 받았고, 스레드에 묶기·쿼리·연결 돌려주기 가운데 하나가 실패(예외 — `Error` 포함. 둘 이상이면 먼저 난 것이 `errorClass`) | 둘 다 있다 |

차례: `startUs ≤ acquireStartUs ≤ acquireEndUs ≤ queryStartUs ≤ queryEndUs ≤ endUs`(query 칸이 `null`이면 그 둘을 빼고 나머지의 차례). 같아도 된다.

### 2-3. `samples.json` — 풀 표본(앱 `GET /samples`)

`{"intervalMs": 1 이상의 JSON 정수, "overflow": true|false, "samples": [표본...]}`. 모르는 칸은 무시한다(객체와 표본 모두). 표본 = `atMs`(ms — 시각 기록과 같은 기준, 0절. μs를 1000으로 나눠 버린 값), `active`(빌려 간 연결), `idle`(쉬는 연결), `awaiting`(연결을 기다리는 스레드 — `threadsAwaitingConnection`), `total`(전체 연결) — 모두 0 이상의 JSON 정수. 네 값은 한 번에 하나씩 읽어 한 순간의 것이 아닐 수 있다(합이 맞지 않을 수 있다 — 분석기는 합을 검사하지 않는다).

### 2-4. `db-activity.csv` — DB 표본(실행 스크립트가 `pg_stat_activity`에서)

첫 줄(빈 줄을 뺀 첫 줄)이 정확히 `at_ms,active,idle,idle_in_transaction,total`. 그 뒤 줄마다 쉼표로 나눈 다섯 칸이 모두 0 이상의 10진 정수. 빈 줄은 건너뛴다.

- `at_ms` = DB 서버의 벽시계 ms, `active`·`idle`·`idle_in_transaction`(`idle in transaction`과 `idle in transaction (aborted)`) = 그 상태인 연결 수, `total` = 센 연결 모두.
- 세는 연결: `backend_type = 'client backend'`, `datname = 'lab'`, `application_name = 'PostgreSQL JDBC Driver'`(pgjdbc의 기본 이름 — 앱의 연결만. 표본을 뜨는 psql 세션과 실행 스크립트의 psql은 빠진다).
- psql 한 세션이 `\watch i=0.2`로 정한 수만큼 뜬다(부하 시간 + 10초). 실행 스크립트는 첫 표본 줄이 나온 뒤에 부하를 시작한다(분석기가 표본이 부하를 덮는지 검사한다 — 3절).

### 2-5. `settings.json` — 떠 있는 설정(앱 `GET /settings`)

JSON 객체. 분석기가 읽는 것은 `hikari.maximumPoolSize`(1 이상의 JSON 정수) 하나다. 다른 칸은 없어도 된다(전체의 뜻은 6절).

## 3. 입력 오류 — 종료 코드 1

입력 오류면 지표를 내지 않는다: `report.json`·`metrics.tsv`를 쓰지 않고, 실행 폴더에 있던 것은 지운다. 표준 오류에 `입력 오류: <까닭>` 한 줄. 분석기 자신의 예외(입력 오류로 가르지 못한 것 — 예: 실행 폴더에 쓸 권한이 없어 `report.json`을 쓰지 못함)도 같게 끝낸다 — 한 줄이 `분석기 오류: <예외 클래스>: <메시지>`이고 종료 1, 보고를 쓰지 않고 있던 것은 지운다.

**지우는 곳**: 인자 가운데 `--run` 바로 뒤에 오는 값마다 그 폴더의 `report.json`·`metrics.tsv` 둘(그 밖의 파일은 지우지 않는다) — 인자 오류여도 그렇다(예: `--run <폴더> --verbose x`, `--run`·`--expect`가 두 번, `--run <폴더> --expect`처럼 값이 없음). 단 `--`로 시작하는 값은 폴더가 아니라 빠진 값(다음 인자의 이름)으로 보아 지우지 않는다(예: `--run --expect x`는 아무것도 지우지 않는다). `.`·`..` 같은 상대 경로는 사용자가 가리킨 실행 폴더로 보고 그대로 쓴다(분석기를 부른 곳 기준). `--run` 바로 뒤의 값이 하나도 없으면(`--run`이 없음, `--run`이 맨 끝, 뒤가 모두 `--`로 시작) 실행 폴더를 알 수 없어 지우지 않는다. 그 폴더가 없으면 지울 것도 없다.

- **인자**: `--run <폴더>`(꼭)와 `--expect <파일>`(선택)만 받는다. 차례는 상관없다. 모르는 인자, 값이 없는 인자, 같은 인자가 두 번(같은 값이어도), `--run`이 없음 → 1. `--run`의 폴더가 없음 → 1.
- **파일**: 다섯 파일 가운데 하나라도 없음, UTF-8로 읽지 못함(UTF-8이 아닌 바이트, 읽기 권한 없음 등), 비었음(공백뿐 포함), JSON 파일이 JSON이 아님 → 1.
- **정답**: 2-1절의 꼴이 틀림(일곱 칸 가운데 하나라도 없음 — `errorCode` 포함, `null`, 형, 범위, `type`·`endpoint`의 값), 같은 `requestId`가 두 줄, 정답 줄이 0개 → 1.
- **시각 기록**: 배열이 아님, 원소가 객체가 아님, 2-2절의 꼴이 틀림, `result`와 query 칸의 짝이 틀림(`ok`·`query-error`인데 query 칸에 `null`, 또는 `acquire-*`인데 query 칸에 값), `result`와 오류 칸의 짝이 틀림(`ok`인데 `errorClass`·`sqlState` 가운데 하나라도 `null`이 아님, 또는 `ok`가 아닌데 `errorClass`가 `null`·칸 없음), `errorClass`·`sqlState`가 문자열도 `null`도 아님(빈 문자열 포함), 시각의 차례가 틀림, 같은 `requestId`가 둘(끝점이 달라도) → 1.
- **풀 표본**: 객체가 아님, `intervalMs`가 1 미만이거나 정수가 아님, `overflow`가 불이 아님, **`overflow`가 `true`**, `samples`가 배열이 아니거나 비었음, 표본의 꼴이 틀림, `atMs`가 앞 표본보다 이름 → 1.
- **풀 표본이 부하를 덮지 않음**: 첫 표본의 `atMs` > 정답의 `sentAtMs` 최소, 또는 마지막 표본의 `atMs` < 정답의 `sentAtMs + elapsedMs` 최대 → 1(같으면 덮는다).
- **DB 표본**: 머리 줄이 다름, 표본 줄이 0개, 다섯 칸의 0 이상 정수가 아닌 줄, `at_ms`가 앞 줄보다 이름 → 1.
- **DB 표본이 부하를 덮지 않음**: 풀 표본과 같은 규칙을 `at_ms`로 — 첫 줄의 `at_ms` > 정답의 `sentAtMs` 최소, 또는 마지막 줄의 `at_ms` < 정답의 `sentAtMs + elapsedMs` 최대 → 1(같으면 덮는다).
- 표본의 **간격**(중간이 빠짐)은 입력 오류가 아니다 — 지표(`pool.sampleGapMaxMs`, `db.sampleGapMaxMs` — 4-3절)로 내고 기대 파일이 상한을 둔다.
- **설정**: 객체가 아님, `hikari`가 객체가 아님, `hikari.maximumPoolSize`가 1 이상의 정수가 아님 → 1.
- **기대 파일**(`--expect`를 줬을 때 — 다섯 입력을 읽은 뒤 검사한다): 파일이 없음, UTF-8로 읽지 못함, JSON이 아님, 비지 않은 객체가 아님, **모르는 지표 이름**(4절의 이름 밖), 지표의 값이 객체가 아님(예: `{"pool.activeMax": 2}`), 값이 `min`·`max` 밖의 키를 가졌거나 둘 다 없음, `min`·`max`가 수가 아님(`null`·문자열 포함), `min > max` → 1.

## 4. 지표

이름과 정의. 값은 모두 수(건수도 수) 또는 `null`(정의되지 않음). ms 값은 μs 차를 1000으로 나눈 것(반올림하지 않는다 — 출력할 때만 5절대로 반올림한다).

공통:
- **분위수**(`p50`·`p95`·`p99`): 가까운 순위 — 값 n개를 오름차순으로 놓고 `x[ceil(p × n) − 1]`(0부터 센다). `max` = 가장 큰 값, `sum` = 합. **값이 하나도 없으면 분위수·`max`·`sum` 모두 `null`**.
- 시각 기록 r의 **연결 대기** `waitMs(r) = (acquireEndUs − acquireStartUs) / 1000` — 연결을 받지 못한 것도 실패할 때까지의 시간으로 든다. 풀이 빌려줄 연결이 500ms(Hikari `aliveBypassWindowMs`) 넘게 쉬었으면 빌려주기 전에 생존 확인(드라이버의 `isValid` — DB 왕복 한 번)을 하므로 그 시간도 연결 대기에 든다. **쿼리 시간** `queryMs(r) = (queryEndUs − queryStartUs) / 1000` — query 칸이 있는 것만.

### 4-1. 건수와 대조 (e = `fast`, `slow` 마다)

| 이름 | 정의 |
|---|---|
| `answers.e.count` | 끝점이 e인 정답 줄 수 |
| `answers.e.errors` | 그 가운데 `status ≠ 200`(0 포함) |
| `answers.e.noResponse` | 그 가운데 `status = 0` |
| `server.e.count` | 끝점이 e인 시각 기록 수 |
| `server.e.result.<결과>` | 그 가운데 `result`가 `ok` · `acquire-timeout` · `acquire-error` · `query-error`인 수(넷 모두 늘 낸다, 없으면 0) |
| `match.answersWithoutRecord` | 같은 `requestId`의 시각 기록이 없는 정답 줄 수 |
| `match.recordsWithoutAnswer` | 같은 `requestId`의 정답 줄이 없는 시각 기록 수 |
| `match.endpointMismatch` | 같은 `requestId`의 시각 기록이 있는데 `endpoint`가 다른 정답 줄 수 |

### 4-2. 끝점별 시간 (e = `fast`, `slow` 마다)

| 이름 | 값의 모임 |
|---|---|
| `e.elapsedMs.{p50,p95,p99,max}` | 끝점이 e인 모든 정답 줄의 `elapsedMs`(오류·무응답 포함) |
| `e.waitMs.{p50,p95,p99,max,sum}` | 끝점이 e인 모든 시각 기록의 `waitMs` |
| `e.queryMs.{p50,p95,p99,max,sum}` | 끝점이 e이고 query 칸이 있는 시각 기록의 `queryMs` |

### 4-3. 풀 표본과 DB 표본

| 이름 | 정의 |
|---|---|
| `pool.maximumPoolSize` | `settings.json`의 `hikari.maximumPoolSize` |
| `pool.sampleIntervalMs` · `pool.sampleCount` | `intervalMs`, 표본 수 |
| `pool.activeMax` · `pool.awaitingMax` · `pool.totalMax` | 모든 표본의 `active`·`awaiting`·`total` 최댓값 |
| `pool.idleMin` | 모든 표본의 `idle` 최솟값 |
| `pool.awaitingSeconds` | **대기가 있던 시간**: 이웃한 표본 쌍 (s_i, s_i+1)마다 `s_i.awaiting > 0`이면 `s_i+1.atMs − s_i.atMs`를 더하고 1000으로 나눈다(초). 마지막 표본은 더하지 않는다. 표본이 하나면 0 |
| `pool.sampleGapMaxMs` | 이웃한 풀 표본의 `atMs` 차(뒤 − 앞) 가운데 가장 큰 것(ms) — 표본이 빠진 구간을 드러낸다. 표본이 하나면 `null` |
| `db.activeMax` · `db.totalMax` | DB 표본의 `active`·`total` 최댓값 |
| `db.sampleGapMaxMs` | 이웃한 DB 표본의 `at_ms` 차 가운데 가장 큰 것(ms). 표본이 하나면 `null` |

표본 전체(기록을 비운 때부터 내보낸 때까지 — 부하 앞뒤의 조용한 때 포함)를 쓴다.

### 4-4. 느린 조회의 연결 대기

| 이름 | 정의 |
|---|---|
| `slow.sentSpreadMs` | 끝점이 `slow`인 정답 줄의 `sentAtMs` 최대 − 최소(ms) — 느린 조회 N건을 k6가 함께 보냈나. 그런 줄이 없으면 `null` |
| `slow.acquireStartSpreadMs` | 끝점이 `slow`인 모든 시각 기록의 `acquireStartUs` (최대 − 최소) / 1000 — 서버에서 함께 연결을 달라고 했나. 그런 기록이 없으면 `null` |
| `slow.waitedOver100msCount` | 끝점이 `slow`인 모든 시각 기록 가운데 `waitMs ≥ 100`인 수(문턱 100ms는 같음을 포함) |
| `slow.waitMatchMaxGapMs` | 아래의 짝마다 `gapMs`(두 **시각**의 차)의 최댓값. 짝이 없으면 `null` |
| `slow.waitMatchMaxDurationDiffMs` | 아래의 짝마다 `durationDiffMs`(두 **시간**의 차)의 최댓값. 짝이 없으면 `null` |

짝 맞추기 — "기다린 느린 조회는 먼저 든 느린 조회가 연결을 돌려준 때에 연결을 받는다"를 잰다:
- W = 끝점 `slow`, `result = ok`, `waitMs ≥ 100`인 기록을 (`acquireEndUs`, `requestId`) 오름차순으로.
- R = 끝점 `slow`, `result = ok`인 기록 모두를 (`queryEndUs`, `requestId`) 오름차순으로(W도 R에 든다 — 그래서 |W| ≤ |R|).
- i번째 짝 = (W[i], R[i]).
  - `gapMs = |W[i].acquireEndUs − R[i].queryEndUs| / 1000` — 두 **시각**(기다린 쪽이 연결을 받은 때, 내준 쿼리가 끝난 때)의 차. 넘겨받은 때가 맞는지를 본다.
  - `durationDiffMs = |(W[i].acquireEndUs − W[i].acquireStartUs) − (R[i].queryEndUs − R[i].queryStartUs)| / 1000` — 두 **시간**(기다린 시간, 내준 쿼리의 시간)의 차. 받은 때가 맞아도 두 요청이 연결을 달라고 한 때가 다르면 그만큼 벌어진다(그래서 `slow.acquireStartSpreadMs`와 함께 본다).
- `report.json`의 `slowWaitMatches`에 짝마다 `requestId`(W[i]), `waitMs`(W[i]), `releasedByRequestId`(R[i]), `releasedByQueryMs`(R[i]의 `queryMs`), `gapMs`, `durationDiffMs`를 W의 차례로 낸다(반올림하지 않은 수).

### 4-5. 빠른 조회를 느린 구간으로 가르기

- 느린 구간 [S, E]: S = 끝점 `slow`인 모든 시각 기록의 `acquireStartUs` 최소, E = 같은 기록들의 `endUs` 최대. `slow` 기록이 없으면 구간이 없다.
- 느린 조회가 쥔 연결 수 `held(t)` = 끝점 `slow`, `result = ok`이고 `acquireEndUs ≤ t < queryEndUs`인 기록 수.
- 끝점 `fast`인 시각 기록 f를 t = `f.acquireStartUs`로 가른다(위에서부터 먼저 맞는 것):
  1. `outside` — 느린 구간이 없거나 t < S 또는 t > E(같으면 구간 안).
  2. `saturated` — `held(t) ≥ pool.maximumPoolSize`(느린 조회가 풀을 모두 쥔 때에 연결을 달라고 했다).
  3. `partial` — 그 밖(느린 구간 안이지만 풀에 느린 조회가 쥐지 않은 연결이 있었다).

| 이름 | 정의 |
|---|---|
| `fast.saturated.count` · `fast.partial.count` · `fast.outside.count` | 칸마다의 수(없으면 0) |
| `fast.saturated.waitMs.p50` · `fast.saturated.waitMs.max` | `saturated` 기록의 `waitMs` |
| `fast.saturated.waitShare` | `saturated` 기록 가운데 같은 `requestId`의 정답 줄이 있는 것만으로 `Σ waitMs / Σ elapsedMs`(정답의 `elapsedMs`). 그런 기록이 없거나 `Σ elapsedMs ≤ 0`이면 `null`. 1을 넘을 수 있다(자르지 않는다) |
| `fast.outside.waitMs.p50` · `.p99` · `.max` | `outside` 기록의 `waitMs` |

## 5. 분석기 — 명령줄, 판정, 출력

```
analyzer --run <실행 폴더> [--expect <기대 파일>]
```

**판정**(입력 오류가 아니면):
1. **늘 0이어야 하는 지표** — 기대 파일이 없어도 견준다: `match.answersWithoutRecord`, `match.recordsWithoutAnswer`, `match.endpointMismatch`. 0이 아니면 다름.
2. 기대 파일의 지표마다: 값이 `null`이면 다름. `min`이 있고 값 < `min`, 또는 `max`가 있고 값 > `max`이면 다름(경계는 포함 — 값 = `min`은 통과). 반올림하지 않은 값으로 견준다.

기대 파일 = `{"<지표 이름>": {"min": 수, "max": 수}, ...}`(하나 이상의 지표, 지표마다 `min`·`max` 가운데 하나 이상).

**종료 코드**: 0 = 다름이 없음 · 1 = 입력 오류 또는 분석기 오류(3절) · 2 = 다름이 하나 이상.

**출력**(종료 코드 0·2일 때 실행 폴더에 쓴다 — 있던 것은 덮어쓴다):
- `metrics.tsv`: 지표마다 한 줄 `<이름>\t<값>\n`, 이름의 문자열 오름차순(UTF-16 단위의 사전순). 값은 소수 셋째 자리에서 반올림(HALF_UP)하고 끝의 0과 소수점을 지운 10진 표기(`601`, `0.998`, `5072.776`, `0`), `null`은 `null`.
- `report.json`: `{"verdict": "pass"|"fail", "expect": <기대 파일의 파일 이름 또는 null>, "differences": [문자열...], "metrics": {이름: 값(metrics.tsv와 같게 반올림한 수, 또는 null)}, "slowWaitMatches": [4-4절의 짝...]}`. `verdict`는 다름이 없으면 `pass`.
- `differences`의 문자열: 늘 0인 지표 `"<이름>: <값> — 늘 0이어야 한다"`, 범위 밖 `"<이름>: <값> — 기대 [<min>, <max>] 밖"`, 값 없음 `"<이름>: 값 없음 — 기대 [<min>, <max>]"`. 늘 0인 지표를 먼저(`match.answersWithoutRecord`, `match.recordsWithoutAnswer`, `match.endpointMismatch`의 차례), 그다음 기대 파일의 차례.
  - 수의 표기: `<값>`은 `metrics.tsv`와 같다(소수 셋째 자리 HALF_UP, 끝의 0과 소수점을 지움). `<min>`·`<max>`는 기대 파일에 적힌 수를 **반올림하지 않고** 끝의 0과 소수점만 지운 10진 표기(`2.001`, `0.9915`, `1`, `0`), 없는 경계는 `null`. 기대 파일에 지수 표기로 적힌 수도 지수 없는 10진 표기로 낸다(`1e3` → `1000`, `1.5E-4` → `0.00015`). 예: `"fast.saturated.waitShare: 0.992 — 기대 [null, 0.9915] 밖"`(값 0.99159…).
- 표준 출력(종료 코드 0·2일 때), 줄의 차례대로:
  1. 지표마다 `<이름>\t<값>`(값의 표기는 `metrics.tsv`와 같다. 지표 줄끼리의 차례는 정하지 않는다).
  2. 짝마다(4-4절의 차례) `slowWaitMatch\t<requestId>\twait=<waitMs>ms\treleasedBy=<releasedByRequestId>\tquery=<releasedByQueryMs>ms\tgap=<gapMs>ms\tdurationDiff=<durationDiffMs>ms` — 수의 표기는 `metrics.tsv`와 같다. 예: `slowWaitMatch\ts3\twait=290.6ms\treleasedBy=s1\tquery=290ms\tgap=0.6ms\tdurationDiff=0.6ms`.
  3. 다름이 없으면 `판정: 일치 (기대 파일 <기대 파일의 파일 이름>)` 또는(기대 파일을 주지 않았으면) `판정: 일치 (기대 파일 없음 — 늘 0인 지표만 견줌)`. 다름이 있으면 `판정: 기대와 다름`, 그 뒤 다름마다(`differences`의 차례) `  - <문자열>`(공백 둘).

## 6. 실행 폴더 — `runs/<시나리오>-<YYYYMMDDTHHMMSS>-r<번호>/`

| 파일 | 내용 |
|---|---|
| `config.env` | 시나리오·반복 번호·시각, git 커밋과 작업 트리가 깨끗했는지(`git_dirty`, 바뀐 경로), **조건**(`pool_size`, `pool_connection_timeout_ms`, `virtual_threads`, `sample_interval_ms`), 부하 모양(도착률, 시간, 느린 조회 수와 때, VU, 두 타임아웃), k6 판 줄과 sha256, 견준 기대 파일(`expect` — 경로, 또는 기대 없이 돌렸으면 `none`), 표의 행 수와 크기, 느린 조회의 조건 값인 행 수(`slow_email_rows`)와 실행 계획(`slow_plan` — `EXPLAIN (FORMAT JSON)`의 노드를 위에서부터 `<노드 종류>[ on <표>][ (parallel)]`로 적어 ` > `로 이음), 두 컨테이너의 CPU·메모리 제한(Docker가 읽은 값), 견준 PostgreSQL 설정과 앱 설정의 수(`pg_settings_checked`, `app_settings_checked`), 떠 있는 GC(`gc`), 떠 있는 JVM이 받은 옵션(`jvm_options`)과 힙 상한(`heap_max_bytes`), 호스트 CPU·메모리·load average(앞·뒤), 워밍업 결과, k6가 시작한 반복 수(`k6_iterations`), 가라앉기에 걸린 시간 |
| `image-check.txt` | 실행 앞에 확인한 이미지 표지: `code_hash`와 앱·분석기의 이미지 id(짓지 않는다 — `scripts/build.sh`) |
| `images.txt` | 앱과 DB 컨테이너의 이미지(`docker compose images`), 그리고 `<이미지> <다이제스트>` 줄: Dockerfile의 바탕 이미지(`FROM` — 짓기와 실행에 쓴 것)와 compose.yaml의 postgres. 다이제스트는 실행 때 이 컴퓨터에 있는 그 태그의 것이다(코드 해시에는 넣지 않는다) |
| `settings.json` | 앱의 `GET /settings`. 대부분 떠 있는 객체에서 읽은 값이다: `hikari`(풀 이름·크기·최소 유휴·연결 대기 상한·idle·maxLifetime·keepalive·검증·누수 감지, 그때의 풀 상태), `pgjdbc`(빌린 연결에서: 드라이버·서버 판, 소켓 타임아웃, `prepareThreshold` 등), `jdbcTemplate`(쿼리 타임아웃 등, `DbCall`과 같은 DataSource인지), `tomcat`(실행기 종류·가상 스레드인지·스레드 수·큐·accept count·연결 수·타임아웃), `threads.requestThreadVirtual`, `sampler`, `runtime`(Java 판, CPU 수, 힙 상한 `maxMemoryBytes`, 떠 있는 GC의 이름 `garbageCollectors`, JVM이 받은 옵션 `inputArguments` — `JAVA_TOOL_OPTIONS` 포함). **떠 있는 객체가 아닌 것**(떠 있는 쪽에서 읽을 API가 없거나, 떠 있는 값을 따로 낸다): `hikari.dataSourceProperties`(드라이버에 넘긴 설정 문자열), `hikari.systemProperties`(JVM 시스템 속성), `threads.virtualThreadsProperty`(설정 문자열 — 떠 있는 값은 `tomcat.executorVirtualThreads`), `pgjdbc.driverManagerLoginTimeoutSeconds`·`pgjdbc.dataSourceLoginTimeoutSeconds`(둘 다 JVM 전역 `DriverManager`의 값 — 연결 하나의 값이 아니다). 읽지 못한 값은 `"읽지 못함: <까닭>"` |
| `pg-settings.csv` | PostgreSQL의 `pg_settings` 전부(`name, setting, unit, source`) — 떠 있는 서버의 값 |
| `warmup-k6-log.txt`, `warmup-k6-stdout.txt` | 워밍업 |
| `k6-log.txt`, `k6-stdout.txt`, `k6-summary.json` | k6 원본 출력 |
| `answers.jsonl`, `timings.json`, `samples.json`, `db-activity.csv` | 2절 |
| `db/pg-stat-statements.csv` | 부하 구간의 `pg_stat_statements`(이 DB의 것 — 기록을 비울 때 같이 비운다) |
| `expect.json` | 견준 기대 파일의 사본 |
| `report.json`, `metrics.tsv`, `analyzer-stdout.txt` | 5절 |

**커밋하는 것**: `runs/`는 gitignore다. 결과의 근거가 되는 실행만 `runs/<묶음 이름>.tar.gz`로 묶어 넣는다 — 묶음에는 실행 폴더마다 분석기의 입력 다섯과 `config.env`·`settings.json`·`pg-settings.csv`·`image-check.txt`·`images.txt`·`expect.json`·`report.json`·`metrics.tsv`·`db/`를 넣고, k6의 원본 로그와 워밍업 로그는 넣지 않는다(정답 줄은 `answers.jsonl`에 있다). 다시 계산: 묶음을 `runs/`에 풀고 `docker compose -f compose.yaml -p connection-pool-lab run --rm --no-deps analyzer --run /runs/<폴더> --expect /runs/<폴더>/expect.json`.

## 7. 실행 차례 (`scripts/run.sh <시나리오> <반복 번호>`)

실패는 표준 오류에 `실패: <까닭>` 한 줄을 내고 종료 1이다. 그렇지 않은 경로 둘: 위치 인자(시나리오, 반복 번호)가 빠지면 bash가 `scripts/run.sh: … <인자 이름>: <안내>` 한 줄을 내고 종료 1, 실패 문장을 달지 않은 명령(`set -euo pipefail`)이 실패하면 그 명령의 오류 출력만 남기고 0이 아닌 코드로 끝난다(실패를 조용히 지나치지는 않는다).

0. 기대 파일: `EXPECT`(주면 꼭 있어야 한다), 주지 않으면 `load/expectations/<시나리오>.json` — 없으면 실패. 기대 없이 돌리는 것은 `EXPECT=none`으로 일부러 고를 때만(`config.env`에 `expect=none`, 분석기는 늘 0인 지표만 견준다).
1. 두 컨테이너가 떠 있고 앱이 준비됐는지(`/actuator/health`가 200이고 최상위 `status`가 `UP`).
2. 이미지를 짓지 않고, 앱·분석기 이미지의 표지가 지금 코드의 해시이고 앱이 그 이미지로 떠 있는지(아니면 실패 — `scripts/build.sh`, `scripts/up.sh`).
3. 설정 기록과 견주기 — 다르면 부하 전에 실패. 기대값은 한 곳에서만 읽는다(겹쳐 적지 않는다):
   - **조건**(환경 변수) ↔ `settings.json`: 풀 크기·최소 유휴·연결 대기 상한·스레드 방식(`tomcat.executorVirtualThreads`)·표본 간격, `jdbcTemplate.sameDataSourceAsDbCall = true`.
   - **compose.yaml**(`docker compose config`) ↔ 떠 있는 것: 앱·DB 컨테이너의 `cpus`·`mem_limit` ↔ Docker가 읽은 `NanoCpus`·`Memory`. postgres 명령의 `-c <이름>=<값>` 모두 ↔ 이 DB·역할로 연 세션의 `current_setting(<이름>)`(글자 그대로 — 데이터베이스·역할에 걸린 값이 명령줄 값을 덮으면 잡힌다). 앱 `JAVA_TOOL_OPTIONS`의 `-XX:+Use<이름>GC` ↔ `runtime.garbageCollectors`(G1이면 모든 이름이 `G1 `로 시작). 앱 `JAVA_TOOL_OPTIONS` 전체(공백으로 나눈 낱낱) ↔ `runtime.inputArguments`(차례 무시, 같은 목록 — 힙 비율 `MaxRAMPercentage` 포함).
   - **application.yml** ↔ `settings.json`: 값이 적힌 잎마다(표: `scripts/run.sh`의 `APP_SETTINGS_MAP` — 키, `settings.json`의 경로, 단위. `20s` 꼴은 단위대로 ms 또는 초로 바꾼다). `${…}`로 환경 변수를 받는 잎도 표에 있어야 하고, 표에 `조건`(위의 조건 견주기가 본다)이나 `-`(견주지 않음과 까닭)로 적혀 있어야 한다. `spring.datasource.hikari.data-source-properties.*`는 표 없이 `hikari.dataSourceProperties`의 같은 키(문자열). 표에 없는 잎이 생기거나, 값이 적힌 잎을 하나도 읽지 못하면 실패한다(견주지 않고 지나가지 않게).
   - **데이터**(`scripts/lib.sh`의 `DATA_ROWS`·`DATA_CUSTOMERS`): 주문 표의 행 수 = `DATA_ROWS`, 느린 조회의 조건 값(`lower(customer_email) = lower(<SLOW_EMAIL>)`)인 행 수 = `DATA_ROWS / DATA_CUSTOMERS`, `orders`에 기본키 밖의 인덱스가 없음, 느린 조회의 `EXPLAIN (FORMAT JSON)`이 구조로 맞음 — `orders`를 읽는 노드가 `Seq Scan` 하나뿐이고, `Index Scan`·`Index Only Scan`·`Bitmap Index Scan`·`Bitmap Heap Scan`·`Gather`·`Gather Merge` 노드와 `Parallel Aware`인 노드가 없음(아니면 노드 목록을 실패 문장에 남긴다).
4. 워밍업: 빠른 조회 20/s × 10초와 1초에 느린 조회 1건. 모두 200이 아니면 실패. 앱 안의 요청이 0이 될 때까지 기다린다.
5. 기록 비우기: `DELETE /records`, `pg_stat_statements_reset()`. 시각 기록이 남았으면 실패.
6. 부하와 DB 표본. DB 표본(psql 한 세션, `application_name = pool-lab-db-sampler`)을 먼저 띄우고 **첫 표본 줄이 나온 뒤에**(최대 5초) k6를 시작한다. 5초를 넘기거나, 부하 뒤 표본이 정한 때(표본 시간 + 20초) 안에 끝나지 않으면 표본을 끝내고(컨테이너 안의 그 세션을 `pg_terminate_backend`로 끝내고 클라이언트가 끝났는지 확인 — 최대 10초) 실패한다. 끝내지 못했으면 그 사실을 실패 문장에 적는다. k6 실패, DB 표본 실패 또는 표본이 비었음, k6가 보내지 못한 반복(`dropped_iterations`), 정답 줄 수 ≠ k6가 시작한 반복 수, 느린 조회의 정답 수 ≠ 계획, 빠른 조회의 정답 수가 `RATE × DURATION_SECONDS`도 그 +1도 아님 → 실패.
7. 가라앉기: `GET /inflight`가 0이 될 때까지(최대 30초, 넘으면 실패). 컨테이너가 여전히 떠 있는지.
8. 내보내기: `timings.json`, `samples.json`, `pg-stat-statements.csv`.
9. 이미지를 한 번 더 확인(짓지 않는다) → 분석. 실행의 종료 코드 = 분석기의 종료 코드(앞 단계의 실패는 1).

시나리오: `calibration`(느린 조회 5건, 기대 `load/expectations/calibration.json`) · `control`(대조군 — 느린 조회 없음, 기대 `load/expectations/control.json`). 부하 모양은 둘이 같다(느린 조회 수만 다르다).

## 8. 알려진 한계

- 연결 대기(`waitMs`)에는 Hikari의 생존 확인 왕복이 들 수 있다: 빌려줄 연결이 500ms(`aliveBypassWindowMs`) 넘게 쉬었으면 빌려주기 전에 드라이버의 `isValid`로 DB에 한 번 다녀온다. 그런 연결을 빌린 요청의 대기는 그 왕복만큼 늘어난다(왕복이 얼마인지는 따로 재지 않았다 — 보정의 구간 밖 대기는 p50 수십 μs, p99 1ms 아래).
- 연결 넘기기는 엄격한 줄 세우기가 아니다(HikariCP 7.1.0 `ConcurrentBag`): 돌려준 연결은 먼저 '쉬는 중'이 된 뒤 기다리는 스레드에 넘겨진다(`requite`). 기다리는 스레드끼리는 먼저 기다린 차례(공정한 `SynchronousQueue`)지만, 그 사이에 막 연결을 달라고 한 스레드가 쉬는 연결 목록을 훑다가 먼저 가져갈 수 있다(`borrow`). 짝 맞추기(4-4절)는 끼어든 쪽이 빠른 조회일 때도 그 빠른 조회가 연결을 돌려줄 때(ms 단위) 기다린 쪽이 받으므로 `gapMs`가 그만큼 커진다.
- DB 표본은 정한 수(부하 시간 + 10초)만큼만 뜬다. 응답이 그보다 늦게 끝나는 부하(긴 타임아웃 등)를 돌리면 "DB 표본이 부하를 덮지 않음"으로 입력 오류가 된다 — 그런 실험은 표본 수를 늘린다.
- `startUs`는 컨트롤러에 든 때다. Tomcat의 큐(스레드가 모두 찼을 때)에서 기다린 시간은 시각 기록에 없다 — 정답의 `sentAtMs`와 `startUs`의 차로 본다(이 분석기는 그 지표를 내지 않는다).
- `queryEndUs`는 쿼리가 끝난 때이고 연결을 실제로 돌려준 때는 그 뒤(`endUs` 앞)다. `held(t)`와 짝 맞추기는 `queryEndUs`를 돌려준 때로 본다 — 차는 실측 1ms 아래(ADR-000 5절의 `gapMs`).
- 풀 표본의 `awaiting`은 연결을 찾는 동안의 짧은 순간에도 1이 된다(Hikari의 `waiters`). `pool.awaitingSeconds`는 표본 간격(50ms) 단위로 거칠다.
- 시계: 앱(μs)과 k6·DB(ms)는 같은 컴퓨터의 벽시계다. 앱은 실행마다 기준을 한 번 잡고 나머지는 단조 시계의 경과로 내지만(0절), k6·DB는 그때그때 벽시계를 읽는다 — 앱의 시각과 k6·DB의 시각을 견주는 것(표본이 부하를 덮는지 등)은 실행 중에 벽시계가 옮겨진 만큼 어긋날 수 있다. 벽시계가 한 번에 옮겨지면(step) 단조 시계는 따라가지 않아 앱의 시각과 벽시계가 벌어지므로, 실행마다(`DELETE /records`) 기준을 다시 잡아 그 벌어짐을 실행 하나 안으로 줄인다. 서버와 부하 발생기를 나누면(task 10) 시계 어긋남을 따로 다뤄야 한다.
