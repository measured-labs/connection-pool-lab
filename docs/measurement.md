# 측정 도구 — 기록의 꼴, 지표의 정의, 판정 규칙

> 이 문서만 보고 분석기(`analyzer/`)의 테스트를 쓸 수 있게 적는다. 코드와 이 문서가 다르면 이 문서가 계약이다(코드를 고친다).
> 흐름: 앱이 요청마다 시각 기록 한 줄과 풀 표본을 메모리에 남긴다 → k6 스크립트(`load/pool.js`)가 요청마다 정답 한 줄을 남긴다 →
> 실행 스크립트(`scripts/run.sh`)가 둘과 DB 표본·설정을 실행 폴더에 모은다 → 분석기가 지표를 내고 기대 파일과 견준다.
> 값을 고른 까닭(행 수, 부하, 기대의 허용 오차)은 `docs/adr/ADR-000-baseline.md`.

## 0. 요청 한 건이 남기는 것

앱의 두 끝점은 모두 한 곳(`app/…/DbCall.kt`)을 거친다. 그곳이 연결을 풀에서 얻고, 얻은 연결로 쿼리를 돌리고, 연결을 돌려준 뒤 시각 기록 한 줄을 남긴다.

| 끝점 | 이름(`endpoint`) | 쿼리 |
|---|---|---|
| `GET /orders/{id}` | `fast` | 기본키로 한 행 |
| `GET /orders/count-by-email?email=` | `slow` | `select count(*) from orders where lower(customer_email) = lower(:email)` — 인덱스가 없어 전체를 훑는다 |

- 두 끝점 모두 머리 `X-Request-Id`(부하 도구가 만든 id)가 없거나 비면 400이고 **시각 기록을 남기지 않는다**.
- 응답: 결과가 `ok`면 200(빠른 조회에서 행이 없으면 404 — 데이터상 생기지 않는다), `acquire-timeout`·`acquire-error`면 503, `query-error`면 500.

시각은 모두 **벽시계**다(앱 μs, k6·표본 ms). 앱, k6, PostgreSQL이 한 컴퓨터의 같은 시계를 쓴다.

## 1. 앱의 측정 기록 — 끝점

| 끝점 | 내용 |
|---|---|
| `GET /timings` | 시각 기록의 JSON 배열(기록된 차례). 원소의 꼴은 2-2절 |
| `GET /samples` | 풀 표본 `{"intervalMs": n, "overflow": 불, "samples": [...]}`(2-3절) |
| `DELETE /records` | 시각 기록과 풀 표본을 비운다(204) |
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
| `errorCode` | 0 이상의 JSON 정수 | k6의 `error_code`(없으면 0. 예: 1050 = 요청 타임아웃) |

"JSON 정수" = 소수점·지수 없이 쓴 수(`1.0`은 정수가 아니다). `null`은 어느 칸에서든 꼴이 틀린 것이다.

### 2-2. `timings.json` — 요청별 시각 기록(앱 `GET /timings`)

JSON 배열(비어도 된다). 원소 = `DbCall`을 거친 요청 하나. 모르는 칸은 무시한다.

| 칸 | 꼴 | 뜻 |
|---|---|---|
| `requestId` | 비지 않은 문자열 | 받은 `X-Request-Id` |
| `endpoint` | `"fast"` · `"slow"` | |
| `startUs` | 0 이상의 JSON 정수(μs) | 요청이 컨트롤러에 든 때(Tomcat의 큐에서 기다린 시간은 들지 않는다) |
| `acquireStartUs` | 같음 | 풀에 연결을 달라고 한 때 |
| `acquireEndUs` | 같음 | 연결을 받은 때, 또는 받지 못하고 실패한 때 |
| `queryStartUs` · `queryEndUs` | 같음, 또는 `null`(칸이 없어도 `null`) | 쿼리를 시작한 때와 끝난 때(실패로 끝나도 끝난 때). 연결을 받지 못했으면 둘 다 `null` |
| `endUs` | 같음 | 연결을 돌려준 뒤(연결을 받지 못했으면 실패한 때) |
| `result` | 아래 넷 가운데 하나 | |

| `result` | 뜻 | `queryStartUs`·`queryEndUs` |
|---|---|---|
| `ok` | 쿼리까지 성공 | 둘 다 있다 |
| `acquire-timeout` | 풀의 연결 대기 상한(`connectionTimeout`) 안에 연결을 받지 못함(Hikari의 `SQLTransientConnectionException`) | 둘 다 `null` |
| `acquire-error` | 연결을 받지 못한 다른 실패(그 밖의 `SQLException`) | 둘 다 `null` |
| `query-error` | 연결은 받았고 쿼리가 실패 | 둘 다 있다 |

차례: `startUs ≤ acquireStartUs ≤ acquireEndUs ≤ queryStartUs ≤ queryEndUs ≤ endUs`(query 칸이 `null`이면 그 둘을 빼고 나머지의 차례). 같아도 된다.

### 2-3. `samples.json` — 풀 표본(앱 `GET /samples`)

`{"intervalMs": 1 이상의 JSON 정수, "overflow": true|false, "samples": [표본...]}`. 표본 = `atMs`(벽시계 ms), `active`(빌려 간 연결), `idle`(쉬는 연결), `awaiting`(연결을 기다리는 스레드 — `threadsAwaitingConnection`), `total`(전체 연결) — 모두 0 이상의 JSON 정수. 네 값은 한 번에 하나씩 읽어 한 순간의 것이 아닐 수 있다(합이 맞지 않을 수 있다 — 분석기는 합을 검사하지 않는다).

### 2-4. `db-activity.csv` — DB 표본(실행 스크립트가 `pg_stat_activity`에서)

첫 줄(빈 줄을 뺀 첫 줄)이 정확히 `at_ms,active,idle,idle_in_transaction,total`. 그 뒤 줄마다 쉼표로 나눈 다섯 칸이 모두 0 이상의 10진 정수. 빈 줄은 건너뛴다.

- `at_ms` = DB 서버의 벽시계 ms, `active`·`idle`·`idle_in_transaction`(`idle in transaction`과 `idle in transaction (aborted)`) = 그 상태인 연결 수, `total` = 센 연결 모두.
- 세는 연결: `backend_type = 'client backend'`, `datname = 'lab'`, `application_name = 'PostgreSQL JDBC Driver'`(pgjdbc의 기본 이름 — 앱의 연결만. 표본을 뜨는 psql 세션과 실행 스크립트의 psql은 빠진다).
- psql 한 세션이 `\watch i=0.2`로 정한 수만큼 뜬다(부하 시간 + 10초).

### 2-5. `settings.json` — 떠 있는 설정(앱 `GET /settings`)

JSON 객체. 분석기가 읽는 것은 `hikari.maximumPoolSize`(1 이상의 JSON 정수) 하나다. 다른 칸은 없어도 된다(전체의 뜻은 6절).

## 3. 입력 오류 — 종료 코드 1

입력 오류면 지표를 내지 않는다: `report.json`·`metrics.tsv`를 쓰지 않고, 실행 폴더에 있던 것은 지운다. 표준 오류에 `입력 오류: <까닭>` 한 줄.

- **인자**: `--run <폴더>`(꼭)와 `--expect <파일>`(선택)만 받는다. 모르는 인자, 값이 없는 인자, 같은 인자가 두 번, `--run`이 없음 → 1. `--run`의 폴더가 없음 → 1.
- **파일**: 다섯 파일 가운데 하나라도 없음, 비었음(공백뿐 포함), JSON 파일이 JSON이 아님 → 1.
- **정답**: 2-1절의 꼴이 틀림(칸 없음, `null`, 형, 범위, `type`·`endpoint`의 값), 같은 `requestId`가 두 줄, 정답 줄이 0개 → 1.
- **시각 기록**: 배열이 아님, 원소가 객체가 아님, 2-2절의 꼴이 틀림, `result`와 query 칸의 짝이 틀림(`ok`·`query-error`인데 query 칸에 `null`, 또는 `acquire-*`인데 query 칸에 값), 시각의 차례가 틀림, 같은 `requestId`가 둘(끝점이 달라도) → 1.
- **풀 표본**: 객체가 아님, `intervalMs`가 1 미만이거나 정수가 아님, `overflow`가 불이 아님, **`overflow`가 `true`**, `samples`가 배열이 아니거나 비었음, 표본의 꼴이 틀림, `atMs`가 앞 표본보다 이름 → 1.
- **표본이 부하를 덮지 않음**: 첫 표본의 `atMs` > 정답의 `sentAtMs` 최소, 또는 마지막 표본의 `atMs` < 정답의 `sentAtMs + elapsedMs` 최대 → 1.
- **DB 표본**: 머리 줄이 다름, 표본 줄이 0개, 다섯 칸의 0 이상 정수가 아닌 줄, `at_ms`가 앞 줄보다 이름 → 1.
- **설정**: 객체가 아님, `hikari`가 객체가 아님, `hikari.maximumPoolSize`가 1 이상의 정수가 아님 → 1.
- **기대 파일**(`--expect`를 줬을 때 — 다섯 입력을 읽은 뒤 검사한다): 파일이 없음, JSON이 아님, 비지 않은 객체가 아님, **모르는 지표 이름**(4절의 이름 밖), 값이 `min`·`max` 밖의 키를 가졌거나 둘 다 없음, `min`·`max`가 수가 아님, `min > max` → 1.

## 4. 지표

이름과 정의. 값은 모두 수(건수도 수) 또는 `null`(정의되지 않음). ms 값은 μs 차를 1000으로 나눈 것(반올림하지 않는다 — 출력할 때만 5절대로 반올림한다).

공통:
- **분위수**(`p50`·`p95`·`p99`): 가까운 순위 — 값 n개를 오름차순으로 놓고 `x[ceil(p × n) − 1]`(0부터 센다). `max` = 가장 큰 값, `sum` = 합. **값이 하나도 없으면 분위수·`max`·`sum` 모두 `null`**.
- 시각 기록 r의 **연결 대기** `waitMs(r) = (acquireEndUs − acquireStartUs) / 1000` — 연결을 받지 못한 것도 실패할 때까지의 시간으로 든다. **쿼리 시간** `queryMs(r) = (queryEndUs − queryStartUs) / 1000` — query 칸이 있는 것만.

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
| `db.activeMax` · `db.totalMax` | DB 표본의 `active`·`total` 최댓값 |

표본 전체(기록을 비운 때부터 내보낸 때까지 — 부하 앞뒤의 조용한 때 포함)를 쓴다.

### 4-4. 느린 조회의 연결 대기

| 이름 | 정의 |
|---|---|
| `slow.waitedOver100msCount` | 끝점이 `slow`인 모든 시각 기록 가운데 `waitMs ≥ 100`인 수(문턱 100ms는 같음을 포함) |
| `slow.waitMatchMaxGapMs` | 아래의 짝마다 `gapMs`의 최댓값. 짝이 없으면 `null` |

짝 맞추기 — "기다린 느린 조회는 먼저 든 느린 조회가 연결을 돌려준 때에 연결을 받는다"를 잰다:
- W = 끝점 `slow`, `result = ok`, `waitMs ≥ 100`인 기록을 (`acquireEndUs`, `requestId`) 오름차순으로.
- R = 끝점 `slow`, `result = ok`인 기록 모두를 (`queryEndUs`, `requestId`) 오름차순으로(W도 R에 든다 — 그래서 |W| ≤ |R|).
- i번째 짝 = (W[i], R[i]), `gapMs = |W[i].acquireEndUs − R[i].queryEndUs| / 1000`.
- `report.json`의 `slowWaitMatches`에 짝마다 `requestId`(W[i]), `waitMs`(W[i]), `releasedByRequestId`(R[i]), `releasedByQueryMs`(R[i]의 `queryMs`), `gapMs`를 W의 차례로 낸다(반올림하지 않은 수).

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

**종료 코드**: 0 = 다름이 없음 · 1 = 입력 오류(3절) · 2 = 다름이 하나 이상.

**출력**(종료 코드 0·2일 때 실행 폴더에 쓴다 — 있던 것은 덮어쓴다):
- `metrics.tsv`: 지표마다 한 줄 `<이름>\t<값>\n`, 이름의 문자열 오름차순(UTF-16 단위의 사전순). 값은 소수 셋째 자리에서 반올림(HALF_UP)하고 끝의 0과 소수점을 지운 10진 표기(`601`, `0.998`, `5072.776`, `0`), `null`은 `null`.
- `report.json`: `{"verdict": "pass"|"fail", "expect": <기대 파일의 파일 이름 또는 null>, "differences": [문자열...], "metrics": {이름: 값(metrics.tsv와 같게 반올림한 수, 또는 null)}, "slowWaitMatches": [4-4절의 짝...]}`. `verdict`는 다름이 없으면 `pass`.
- `differences`의 문자열: 늘 0인 지표 `"<이름>: <값> — 늘 0이어야 한다"`, 범위 밖 `"<이름>: <값> — 기대 [<min>, <max>] 밖"`, 값 없음 `"<이름>: 값 없음 — 기대 [<min>, <max>]"`(없는 경계는 `null`). 늘 0인 지표를 먼저, 그다음 기대 파일의 차례.
- 표준 출력: 지표마다 `<이름>\t<값>`, 짝마다 `slowWaitMatch\t…`, 그리고 `판정: 일치 …` 또는 `판정: 기대와 다름`과 다름마다 `  - <문자열>`.

## 6. 실행 폴더 — `runs/<시나리오>-<YYYYMMDDTHHMMSS>-r<번호>/`

| 파일 | 내용 |
|---|---|
| `config.env` | 시나리오·반복 번호·시각, git 커밋과 작업 트리가 깨끗했는지(`git_dirty`, 바뀐 경로), **조건**(`pool_size`, `pool_connection_timeout_ms`, `virtual_threads`, `sample_interval_ms`), 부하 모양(도착률, 시간, 느린 조회 수와 때, VU, 두 타임아웃), k6 판 줄과 sha256, 워밍업 결과, 표의 행 수와 크기, 두 컨테이너의 CPU·메모리 제한(Docker가 읽은 값), 호스트 CPU·메모리·load average(앞·뒤), k6가 시작한 반복 수(`k6_iterations`), 가라앉기에 걸린 시간 |
| `image-check.txt` | 실행 앞에 확인한 이미지 표지: `code_hash`와 앱·분석기의 이미지 id(짓지 않는다 — `scripts/build.sh`) |
| `images.txt` | 앱과 DB의 이미지, `postgres:18.7`의 다이제스트 |
| `settings.json` | 앱의 `GET /settings` — 떠 있는 객체에서 읽은 값: `hikari`(풀 이름·크기·최소 유휴·연결 대기 상한·idle·maxLifetime·keepalive·검증·누수 감지, 드라이버에 넘긴 속성, Hikari 시스템 속성, 그때의 풀 상태), `pgjdbc`(빌린 연결에서: 드라이버·서버 판, 소켓 타임아웃, `prepareThreshold`, 로그인 타임아웃), `jdbcTemplate`(쿼리 타임아웃 등, `DbCall`과 같은 DataSource인지), `tomcat`(실행기 종류·가상 스레드인지·스레드 수·큐·accept count·연결 수·타임아웃), `threads`, `sampler`, `runtime`. 읽지 못한 값은 `"읽지 못함: <까닭>"` |
| `pg-settings.csv` | PostgreSQL의 `pg_settings` 전부(`name, setting, unit, source`) — 떠 있는 서버의 값 |
| `warmup-k6-log.txt`, `warmup-k6-stdout.txt` | 워밍업 |
| `k6-log.txt`, `k6-stdout.txt`, `k6-summary.json` | k6 원본 출력 |
| `answers.jsonl`, `timings.json`, `samples.json`, `db-activity.csv` | 2절 |
| `db/pg-stat-statements.csv` | 부하 구간의 `pg_stat_statements`(이 DB의 것 — 기록을 비울 때 같이 비운다) |
| `expect.json` | 견준 기대 파일의 사본 |
| `report.json`, `metrics.tsv`, `analyzer-stdout.txt` | 5절 |

**커밋하는 것**: `runs/`는 gitignore다. 결과의 근거가 되는 실행만 `runs/<묶음 이름>.tar.gz`로 묶어 넣는다 — 묶음에는 실행 폴더마다 분석기의 입력 다섯과 `config.env`·`settings.json`·`pg-settings.csv`·`image-check.txt`·`images.txt`·`expect.json`·`report.json`·`metrics.tsv`·`db/`를 넣고, k6의 원본 로그와 워밍업 로그는 넣지 않는다(정답 줄은 `answers.jsonl`에 있다). 다시 계산: 묶음을 `runs/`에 풀고 `docker compose -f compose.yaml -p connection-pool-lab run --rm --no-deps analyzer --run /runs/<폴더> --expect /runs/<폴더>/expect.json`.

## 7. 실행 차례 (`scripts/run.sh <시나리오> <반복 번호>`)

1. 두 컨테이너가 떠 있고 앱이 준비됐는지(`/actuator/health`가 200이고 최상위 `status`가 `UP`).
2. 이미지를 짓지 않고, 앱·분석기 이미지의 표지가 지금 코드의 해시이고 앱이 그 이미지로 떠 있는지(아니면 실패 — `scripts/build.sh`, `scripts/up.sh`).
3. 설정 기록. 주문 표의 행 수가 `DATA_ROWS`인지, `settings.json`의 풀 크기·최소 유휴·연결 대기 상한·스레드 방식·표본 간격이 이 실행의 조건(환경 변수)과 같은지, `pg_settings`의 `max_parallel_workers_per_gather = 0`·`jit = off`인지 — 다르면 실패.
4. 워밍업: 빠른 조회 20/s × 10초와 1초에 느린 조회 1건. 모두 200이 아니면 실패. 앱 안의 요청이 0이 될 때까지 기다린다.
5. 기록 비우기: `DELETE /records`, `pg_stat_statements_reset()`. 시각 기록이 남았으면 실패.
6. 부하와 DB 표본(동시에). k6 실패, DB 표본 실패, k6가 보내지 못한 반복(`dropped_iterations`), 정답 줄 수 ≠ k6가 시작한 반복 수, 느린 조회의 정답 수 ≠ 계획, 빠른 조회의 정답 수가 `RATE × DURATION_SECONDS`도 그 +1도 아님 → 실패.
7. 가라앉기: `GET /inflight`가 0이 될 때까지(최대 30초, 넘으면 실패). 컨테이너가 여전히 떠 있는지.
8. 내보내기: `timings.json`, `samples.json`, `pg-stat-statements.csv`.
9. 이미지를 한 번 더 확인(짓지 않는다) → 분석. 실행의 종료 코드 = 분석기의 종료 코드(앞 단계의 실패는 1).

시나리오: `calibration`(느린 조회 5건, 기대 `load/expectations/calibration.json`) · `control`(대조군 — 느린 조회 없음, 기대 `load/expectations/control.json`). 부하 모양은 둘이 같다(느린 조회 수만 다르다).

## 8. 알려진 한계

- `startUs`는 컨트롤러에 든 때다. Tomcat의 큐(스레드가 모두 찼을 때)에서 기다린 시간은 시각 기록에 없다 — 정답의 `sentAtMs`와 `startUs`의 차로 본다(이 분석기는 그 지표를 내지 않는다).
- `queryEndUs`는 쿼리가 끝난 때이고 연결을 실제로 돌려준 때는 그 뒤(`endUs` 앞)다. `held(t)`와 짝 맞추기는 `queryEndUs`를 돌려준 때로 본다 — 차는 실측 1ms 아래(ADR-000 5절의 `gapMs`).
- 풀 표본의 `awaiting`은 연결을 찾는 동안의 짧은 순간에도 1이 된다(Hikari의 `waiters`). `pool.awaitingSeconds`는 표본 간격(50ms) 단위로 거칠다.
- 시계: 앱(μs)과 k6·DB(ms)는 같은 컴퓨터의 벽시계다. 서버와 부하 발생기를 나누면(task 10) 시계 어긋남을 따로 다뤄야 한다.
