# 들인 것 — 정말 필요한가, 왜, 고른 것과 판

> 고르는 차례: ①정말 필요한가 ②이미 있나 ③JDK ④프레임워크 기본 기능 ⑤이미 들인 의존성 ⑥새 의존성.
> 조사 전문(선택지마다의 장단점, 출처 URL, 숨은 기본값을 읽은 소스): `docs/research/dependencies-draft.md`(2026-12-04). 아래는 그 가운데 정해진 것(명세의 "의존성 목록" — 사용자 확인 12-04)과 task 01을 구현하며 실제 판에서 다시 확인한 것이다.
> 실제 판의 확인(2026-12-04): 지은 앱 이미지의 `app.jar` 안 `BOOT-INF/lib`, 분석기 이미지의 `/opt/analyzer/lib`, 떠 있는 앱의 `GET /settings`, 떠 있는 DB의 `version()`·`pg_settings`, `k6 version`과 바이너리 sha256.

## 1. 판

| 자리 | 고른 것 · 판 | 실제로 확인한 곳 |
|---|---|---|
| JDK | Temurin **25.0.5.1+2**, 컨테이너 안에서만. 짓기 `gradle:9.9.2-jdk25-noble`, 실행 `eclipse-temurin:25.0.5.1_2-jre-noble` | 두 이미지의 `java -version` = `Temurin-25.0.5.1+2`, 앱 `/settings`의 `runtime.javaVersion` = `25.0.5.1` |
| 빌드 | Gradle **9.9.2**(짓기 이미지에 든 것 — 래퍼를 두지 않는다), Kotlin DSL, 모듈 `app`·`analyzer` | `gradle --version` |
| Kotlin | **2.4.21** (`gradle.properties`) | `kotlin-stdlib-2.4.21.jar`(앱·분석기) |
| Spring Boot | **4.2.0** — Framework 7.1.0, Tomcat 11.0.27, Jackson 3.1.8 | `spring-boot-4.2.0.jar`, `spring-core-7.1.0.jar`, `spring-jdbc-7.1.0.jar`, `tomcat-embed-core-11.0.27.jar`, `jackson-databind-3.1.8.jar` |
| 연결 풀 | HikariCP **7.1.0**(Boot 관리) | `HikariCP-7.1.0.jar` |
| 드라이버 | pgjdbc **42.7.14**(Boot 관리) | `postgresql-42.7.14.jar`, `/settings`의 `pgjdbc.driverVersion` |
| DB | `postgres:18.7` + `pg_stat_statements` | `version()` = `PostgreSQL 18.7 (Debian 18.7-1.pgdg13+5)`, 다이제스트는 실행마다 `images.txt` |
| 부하 | k6 **v2.4.0** — 판 줄 `k6 v2.4.0 (commit/dd9395906d, go1.26.11, linux/amd64)`, sha256 `e24c0e74…` | `scripts/lib.sh`의 `require_k6`가 실행마다 견준다 |
| 테스트 | JUnit Jupiter 6.1.3 + kotlin-test(`kotlin-test-junit5`, `junit-platform-launcher`) — 분석기 모듈. Testcontainers 없음 | Boot BOM. 테스트는 다른 워커가 `docs/measurement.md`에서 쓴다 |

앱이 들이는 것은 Boot 스타터 셋(`webmvc`, `jdbc`, `actuator` — health만 연다)과 `jackson-module-kotlin`, `kotlin-reflect`, 드라이버뿐이다. 분석기는 `jackson-databind`만. 새 라이브러리는 없다.

## 2. 구현하며 정한 것

### 짓기 이미지 — `gradle:9.9.2-jdk25-noble`(래퍼 없음)

- 조사 문서는 짓기 단계를 통신 실험과 같은 `eclipse-temurin:25.0.5.1_2-jdk-noble` + Gradle 래퍼로 적었다. 이 저장소에는 래퍼가 없다.
- 선택지: (가) 래퍼를 만들어 넣고(바이너리 `gradle-wrapper.jar`를 커밋) 짓기 때마다 배포판(약 130MB)을 받는다. (나) Gradle 9.9.2가 든 공식 이미지에서 `gradle`을 부른다 — 그 이미지의 JDK가 실행 이미지와 같은 Temurin 25.0.5.1+2임을 확인했다(위 표).
- 고른 것: (나). 바이너리를 커밋하지 않고, 이미 이 컴퓨터에 있는 이미지를 쓰며, Gradle 판이 이미지 태그로 고정된다. 이 컴퓨터의 JDK와 Gradle은 쓰지 않는다.

### 연결을 얻는 곳과 쿼리를 도는 곳 — `DbCall`(직접 얻은 연결을 스레드에 묶는다)

- 연결 대기와 쿼리 시간을 요청마다 가르려면 "연결을 받은 때"를 앱이 알아야 한다. `@Transactional`이나 `JdbcClient`만 쓰면 연결을 얻는 일이 Spring 안에 숨는다.
- 고른 것: `DbCall`이 `DataSource.getConnection()`을 직접 부르고(앞뒤 시각을 잰다), 받은 연결을 `TransactionSynchronizationManager`에 묶은 뒤 자동 구성된 `JdbcClient`로 쿼리를 돈다. `DataSourceUtils.getConnection`이 묶인 연결을 먼저 찾으므로 새 연결을 빌리지 않고, `spring.jdbc.template.*`(쿼리 타임아웃 등)이 그대로 걸린다. `/settings`의 `jdbcTemplate.sameDataSourceAsDbCall`이 두 DataSource가 같은 객체인지 보이고 실행 스크립트가 견준다. 보정 실행에서 풀 3에 느린 조회 5건이 정확히 연결 3개만 썼다(`pool.activeMax` 3, `db.activeMax` 3 — 요청 하나가 연결을 둘 빌렸다면 막혔다).
- 버린 것: Hikari의 Micrometer 타이머(`hikaricp.connections.acquire`) — 분위수가 없고 요청별이 아니다(조사 2-3절). 쓸 일이 생기면 Actuator의 `metrics`를 연다.

### 지표 표본 — 앱 안의 표본 스레드 + `psql \watch`

- 풀 표본: 앱 안의 데몬 스레드가 50ms마다 `HikariPoolMXBean`을 읽는다(조사 9절의 (다)). 밖에서 Actuator를 긁으면 요청 스레드가 다 찼을 때 빠진다.
- DB 표본: psql 한 세션이 `\watch i=0.2 c=<수>`로 `pg_stat_activity`를 정한 수만큼 뜨고 스스로 끝난다. 표본마다 `docker exec`를 새로 띄우지 않는다(띄우는 데 수십 ms). 앱의 연결만 센다(`application_name = 'PostgreSQL JDBC Driver'`).

## 3. 숨은 기본값 — 명시한 곳과 떠 있는 값

설정 파일: 앱 `app/src/main/resources/application.yml`, DB `compose.yaml`의 `command`. 떠 있는 값은 실행마다 `settings.json`(앱)과 `pg-settings.csv`(DB)에 남고, 실행 스크립트가 두 파일의 명시한 값과 견준다(`docs/measurement.md` 7절). 아래 "떠 있는 값"은 2026-12-04 보정 실행의 것이다.

| 무엇 | 명시한 값 | 떠 있는 값 | 비고 |
|---|---|---|---|
| Hikari `maximumPoolSize` · `minimumIdle` | `POOL_SIZE`(기본 10) · 같은 값 | 조건대로(보정 3) | 풀이 처음부터 다 찬다 |
| Hikari `connectionTimeout` | `POOL_CONNECTION_TIMEOUT_MS`(기본 30000) | 30000 | 250 미만이면 Hikari가 30000으로 바꾼다 — 실행 스크립트가 떠 있는 값과 견준다 |
| Hikari `idleTimeout` · `maxLifetime` · `keepaliveTime` · `validationTimeout` · `leakDetectionThreshold` | 600000 · 1800000 · 120000 · 5000 · 0 | 같음 | |
| Hikari 시스템 속성(`aliveBypassWindowMs` 500, `housekeeping.periodMs` 30000, `timeoutMs.floor` 250) | 주지 않음 | `설정 안 됨(Hikari 기본값)` | 기본값은 조사 2-1절(소스) |
| 드라이버 로그인 타임아웃 | 주지 않음 | **30초**(`DriverManager`·DataSource 모두) | Hikari가 `connectionTimeout`(30000)에서 계산해 덮어쓴 값 — 조사 2-1절의 식 `max(1, (500 + 30000)/1000)`과 맞다 |
| pgjdbc `socketTimeout` · `connectTimeout` · `cancelSignalTimeout` · `prepareThreshold` · `preparedStatementCacheQueries` · `tcpKeepAlive` | 0 · 10 · 10 · 5 · 256 · false | 소켓 타임아웃(`networkTimeout`) 0, `prepareThreshold` 5 | 나머지는 드라이버에 넘긴 속성으로 남는다(연결에서 읽는 API가 없다) |
| `spring.jdbc.template.query-timeout` | 0s | `JdbcTemplate.queryTimeout` 0 | 0 = 끊지 않는다 |
| Tomcat 스레드 · min-spare · 큐 · accept-count · max-connections · 타임아웃 | 200 · 10 · 2147483647 · 100 · 8192 · 20s | 같음(`maxQueueSize`·실행기 큐의 남은 용량 2147483647) | 스레드가 다 차면 거절하지 않고 쌓는다 |
| 가상 스레드 | `VIRTUAL_THREADS`(기본 false) | 실행기 `ThreadPoolExecutor`, 요청 스레드가 가상 아님 | task 02에서만 조건으로 켠다 |
| PostgreSQL `max_connections` · `superuser_reserved_connections` · `reserved_connections` | 100 · 3 · 0 | 같음 | |
| PostgreSQL `statement_timeout` · `lock_timeout` · `idle_in_transaction_session_timeout` · `transaction_timeout` · `idle_session_timeout` | 모두 0 | 같음 | 베이스라인은 끊지 않는다(README) |
| PostgreSQL `shared_buffers` · `work_mem` | 128MB · 4MB | 같음 | 표(325MB)는 shared_buffers보다 크다 — 나머지는 컨테이너의 페이지 캐시(메모리 1g) |
| PostgreSQL `max_parallel_workers_per_gather` | **0**(기본 2) | 0 | 까닭: ADR-000 3절 |
| PostgreSQL `jit` | **off**(기본 on) | off | 까닭: ADR-000 3절 |
| PostgreSQL `io_method` · `io_workers` · `track_io_timing` | worker · 3 · on | 같음 | `track_io_timing`은 기본 off — `pg_stat_statements`의 I/O 시간을 채우려고 켰다 |
| JVM의 힙 상한 | `-XX:MaxRAMPercentage=75`(compose.yaml의 `JAVA_TOOL_OPTIONS`, 기본 25) | `maxMemoryBytes` 603979776(768m의 75% = 576MiB) | 까닭: ADR-000 2절. 실행 스크립트가 `JAVA_TOOL_OPTIONS` 전체를 `runtime.inputArguments`와 견준다 |
| JVM의 GC | `-XX:+UseG1GC`(compose.yaml의 `JAVA_TOOL_OPTIONS`) | `G1 Young Generation`·`G1 Concurrent GC`·`G1 Old Generation`(`/settings`의 `runtime.garbageCollectors`) | 주지 않으면 메모리 768m에서 JDK 25가 SerialGC를 고른다 — 까닭: ADR-000 2절. 실행 스크립트가 견준다 |

## 4. 조사 문서와 실제가 달랐던 것

- 조사 문서와 실제 판은 모두 같았다(표 1). 조사가 "확인하지 못함"으로 남긴 것 가운데 이번에 본 것:
  - **k6 `constant-arrival-rate`의 반복 수**: 20/s × 30s에서 600건인 실행과 601건인 실행이 모두 나왔다(같은 스크립트·조건). 끝 경계에 반복 하나를 더 시작하는 때가 있다. 실행 스크립트는 정답 줄 수를 k6가 시작한 반복 수(`iterations`)와 견주고, 빠른 조회 수는 600 또는 601을 받는다.
  - **`per-vu-iterations`의 동시 출발**: 느린 조회 5건의 `sentAtMs`가 0~1ms 안이었다(보정 실행). 지금은 실행마다 분석기의 `slow.sentSpreadMs`로 보고 보정의 기대가 상한을 둔다(ADR-000 5절).
  - **initdb가 `max_connections`·`shared_buffers`를 줄이는지**: 명시한 값이 그대로 떠 있다(`pg-settings.csv`의 `source = command line`).
- JIT: 조사는 "큰 훑기는 JIT 컴파일 시간이 섞인다"고 적었지만, 이 표(300만 행)에서는 느린 조회의 계획 비용(78,334)이 `jit_above_cost`(100,000)보다 작아 `jit = on`이어도 JIT가 돌지 않았다(`EXPLAIN ANALYZE`에 JIT 절이 없다). 그래도 off로 고정했다 — ADR-000 3절.
