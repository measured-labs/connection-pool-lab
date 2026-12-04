# 의존성 목록 초안 — 연결 풀 실험

> 작성: 2026-12-04 · 대상 명세: `docs/plans/2026-12-04/pool-experiment/requirement-spec.md`(합의됨 12-04 14:43) · 상태: **초안 — 사용자 확인 전**
> 읽는 법: 자리마다 "정말 필요한가 → 선택지와 장단점 → 권하는 안 → 확인한 판 → 측정을 흐릴 수 있는 숨은 기본값" 차례로 적었다. 판과 기본값은 이 문서를 쓰며(2026-12-04) 직접 연 곳에서 옮겼다 — 공식 문서 URL, Maven Central의 jar·소스 jar, Docker Hub 태그 API, GitHub 릴리스 API. 소스에서 읽은 것은 `파일:줄`이 아니라 클래스·필드 이름으로 적는다(판이 바뀌면 줄이 움직인다). 열지 못한 것은 "확인하지 못함"으로 적었다.
> 고르는 차례(하네스의 "덜 만드는 순서"): ①정말 필요한가 ②이미 있나 ③JDK ④프레임워크 기본 기능 ⑤이미 들인 의존성 ⑥새 의존성.
> 통신 실험 = `communication-reliability-lab`(같은 조직의 이웃 저장소). 그 저장소의 값은 상대 경로와 줄로 근거를 댄다.

---

## 0. 통신 실험이 실제로 쓴 판 (그 저장소의 파일에서)

| 항목 | 값 | 근거(communication-reliability-lab) |
|---|---|---|
| Kotlin | 2.4.21 | `gradle.properties:2` |
| Spring Boot | 4.2.0 | `gradle.properties:3` |
| Gradle 래퍼 | 9.9.2 | `gradle/wrapper/gradle-wrapper.properties:3` |
| JDK | Temurin 25.0.5.1+2 — 빌드 `eclipse-temurin:25.0.5.1_2-jdk-noble`, 실행 `…-jre-noble`, 툴체인 25 | `Dockerfile:5,27`, `chain-link/build.gradle.kts:13` |
| PostgreSQL | `postgres:18.7`, `-c max_connections=100`, `cpus: 2`, `mem_limit: 1g` | `compose.yaml:42-46` |
| Hikari | 풀 10, 최소 유휴 10, 연결 대기 1000ms | `chain-link/src/main/resources/chain-link.yml:28-30` |
| Tomcat | 스레드 200, min-spare 10, accept-count 100, max-connections 8192, connection-timeout 20s | `chain-link.yml:9-13` |
| 가상 스레드 | `spring.threads.virtual.enabled: ${VIRTUAL_THREADS:false}` | `chain-link.yml:22`, `compose.yaml:20` |
| Actuator | `health`만 열어 둠 | `chain-link.yml:99-106` |
| 떠 있는 설정 읽기 | `HikariDataSource`를 꺼내 `/settings`로 내보냄 | `chain-link/src/main/kotlin/lab/reliability/chain/ChainLinkConfiguration.kt:250-253` |
| k6 | v2.4.0, 판 줄과 sha256을 대조 | `scripts/lib.sh:8`, `scripts/run.sh:21` |
| k6 요청 타임아웃 | 기본 60s를 쓰지 않고 시나리오마다 `REQUEST_TIMEOUT`(예: 5s) | `scripts/run.sh:33,49` |
| 한 번 짓기 | `scripts/build.sh`만 짓는다. 코드 해시를 이미지 표지(`LABEL`)로 넣고 실행·띄우기는 표지만 본다 | `scripts/build.sh:1-38`, `Dockerfile:25-29`, `scripts/lib.sh:100-117` |
| 테스트 | `kotlin-test-junit5` + `junit-platform-launcher`, 테스트 전용 Docker 대상 | `analyzer/build.gradle.kts:72-74`, `Dockerfile:48-53` |
| 버전 맞추기 | `platform("…spring-boot-dependencies:$springBootVersion")`, 의존성 관리 플러그인 없음 | `chain-link/build.gradle.kts:21` |

`seat-reservation-lab` ADR-002(`docs/adr/ADR-002-db-baseline.md`)의 풀 조건: Tomcat 스레드 200·Hikari 대기 30s·`max_connections` 100, 풀 10/20/40(63행). 결과로 남은 것: 처리량은 DB CPU가 먼저 포화돼 풀과 무관(L2 2,867/2,866/2,866, 590행), 같은 좌석 중복 성공의 상한 = 풀 크기(231행). 풀 20·40이 더 나쁘다는 판정은 측정 경로(무선/유선) 차이로 철회됐다(590행) — 이 실험도 측정 경로를 같게 둘 것에 넣는다. 그 저장소는 Spring Boot 3.5, PostgreSQL 16, JPA였다(README 5행) — 판이 달라 수치를 직접 견주지 않는다.

---

## 1. JDK · Kotlin · Spring Boot · Gradle

**정말 필요한가**: 언어·프레임워크는 명세가 정했다(통신 실험과 같은 판). 남은 것은 판의 확인이다.

| 자리 | 권하는 판 | 확인한 곳(2026-12-04) | 지금의 최신과 다른가 |
|---|---|---|---|
| JDK | Temurin **25.0.5.1+2**(컨테이너 안에서만) | GitHub API `adoptium/temurin25-binaries/releases/latest` → `jdk-25.0.5.1+2`(2026-11-18) | 같다 |
| Kotlin | **2.4.21** | Boot 4.2.0 BOM의 `kotlin.version` 2.4.21 | **다르다** — GitHub API `JetBrains/kotlin/releases/latest`가 `v2.5.0`(2026-12-02)을 낸다 |
| Spring Boot | **4.2.0** | Maven Central `spring-boot/maven-metadata.xml` latest·release 4.2.0 | 같다 |
| Gradle 래퍼 | **9.9.2** | https://services.gradle.org/versions/current → `9.9.3`(빌드 2026-11-27) | **다르다** — 9.9.3이 나왔다 |

- Boot 4.2.0이 관리하는 판(`spring-boot-dependencies-4.2.0.pom`, Maven Central에서 받아 읽음): Spring Framework 7.1.0 · Tomcat 11.0.27 · HikariCP **7.1.0** · PostgreSQL JDBC **42.7.14** · Micrometer 1.18.0 · Jackson 3.1.8 · JUnit Jupiter 6.1.3 · Testcontainers 2.0.5 · Flyway 12.11.0 · Kotlin 2.4.21. 통신 실험 `docs/dependencies.md:13`의 목록과 같다.
- JDK 25를 고르는 까닭은 통신 실험과 같다(JEP 491 — `synchronized`에서 가상 스레드가 묶이지 않음, Release 24). 이번에는 JEP 문서를 다시 열지 않았다 — 통신 실험의 조사(`docs/plans/2026-11-23/communication-reliability-experiment/research/dependencies-draft.md` 1-1절, 11-24 확인)를 근거로 둔다.
- 구성: 이 실험은 서비스가 하나다. Gradle 모듈은 앱 하나 + 분석기 하나(통신 실험의 `analyzer`와 같은 꼴, Spring 없음)로 시작한다. Dockerfile의 짓기 단계와 실행 이미지는 통신 실험과 같은 태그를 쓴다.
- 측정에 주는 영향: 판은 "같게 둘 것". 실행 기록에 이미지 다이제스트를 남긴다(통신 실험의 `images.txt` 방식).

---

## 2. 연결 풀 — HikariCP 7.1.0 (Boot 관리)

**정말 필요한가**: 예 — 재는 대상 그 자체다. `spring-boot-starter-jdbc`가 끌어오는 기본 풀이다(④). 다른 풀(Tomcat JDBC, DBCP2)은 견줄 대상이 아니다.

### 2-1. 기본값 (HikariCP 7.1.0 소스 jar의 `HikariConfig`에서 읽음)

| 설정 | 기본값 | 소스에서 본 것 | 이 실험에서 |
|---|---|---|---|
| `maximumPoolSize` | **10** | `DEFAULT_POOL_SIZE = 10` | 조건마다 명시(task 03에서 바꾸는 값) |
| `minimumIdle` | **= maximumPoolSize** | 생성자에서 `-1`, `validateNumerics()`에서 `minIdle < 0 \|\| minIdle > maxPoolSize`면 `maxPoolSize` | 풀 크기와 같게 명시(풀이 처음부터 다 찬다 — 연결을 만드는 시간이 측정에 섞이지 않게) |
| `connectionTimeout` | **30000ms** | `CONNECTION_TIMEOUT = SECONDS.toMillis(30)` | 명시. **250ms보다 작게 주면 경고 한 줄과 함께 조용히 30000ms로 바뀐다**(`SOFT_TIMEOUT_FLOOR` 250ms, 시스템 속성 `com.zaxxer.hikari.timeoutMs.floor`) — task 04에서 짧은 상한을 잴 때 떠 있는 값으로 확인해야 한다 |
| `idleTimeout` | 600000ms(10분) | `IDLE_TIMEOUT = MINUTES.toMillis(10)` | `minimumIdle = maximumPoolSize`이면 쓰이지 않는다 |
| `maxLifetime` | 1800000ms(30분) | `MAX_LIFETIME = MINUTES.toMillis(30)`. 30s보다 작으면 30분으로 되돌림 | 실행이 30분을 넘으면 실행 도중 연결이 바뀐다 — 명시하고 `hikaricp.connections.creation`의 수를 기록 |
| `keepaliveTime` | 120000ms(2분) | `DEFAULT_KEEPALIVE_TIME = MINUTES.toMillis(2)`. 30s 미만이거나 `maxLifetime` 이상이면 끔. 6.3.0부터 흔들림 20%(CHANGES) | 유휴 연결에 2분마다 확인 질의가 간다 — 명시 |
| `validationTimeout` | 5000ms | `VALIDATION_TIMEOUT = SECONDS.toMillis(5)` | 명시 |
| `leakDetectionThreshold` | **0(꺼짐)** | 필드 기본 0. 2000ms 미만이거나 `maxLifetime`보다 크면 끔 | 꺼 둔다(켜면 로그만 늘고 동작은 같다). 쓸 때는 2s 이상 |

소스에서 찾은, 문서 표에 없는 숨은 동작:

- **빌려줄 때의 생존 확인**: `HikariPool.getConnection`은 연결이 마지막으로 쓰인 지 `aliveBypassWindowMs`(기본 **500ms**, 시스템 속성 `com.zaxxer.hikari.aliveBypassWindowMs`)가 지났으면 `isConnectionDead()` → `Connection.isValid()`로 DB에 한 번 왕복한다. 부하가 낮을 때 빠른 API의 지연에 왕복 하나가 더 섞인다 — 대조군과 조건이 같은 부하면 같게 섞이지만, "연결을 얻는 시간"(아래 `acquire`)에 이 왕복이 들어간다.
- **로그인 타임아웃을 Hikari가 정한다**: `PoolBase.setLoginTimeout`이 드라이버의 `loginTimeout`을 `max(1, (500 + connectionTimeout)/1000)`초로 덮어쓴다.
- **`SQLTimeoutException`은 연결을 버리지 않는다**(6.2.0부터, CHANGES "#2238 handle SQLTimeoutException without eviction") — 쿼리 타임아웃으로 끊긴 연결은 풀에 돌아간다.
- **가상 스레드**: 7.1.0 CHANGES "merged #2402 avoid virtual-thread yield spin in ConcurrentBag". 소스(`ConcurrentBag.requite`)는 돌려주는 스레드가 가상 스레드면 `Thread.yield()` 대신 `parkNanos(10µs)`를 쓴다. 기다리는 쪽은 `SynchronousQueue(true)`(공정)에서 `poll(timeout)`한다.
- **풀 채우기와 정리**: 하우스키퍼가 30초마다 돈다(`housekeepingPeriodMs`, 시스템 속성 `com.zaxxer.hikari.housekeeping.periodMs`).

### 2-2. 풀 크기 식의 원문

- 위치: HikariCP 위키 "About Pool Sizing", 절 **"The Formula"**(앞 절 "Limited Resources") — https://github.com/brettwooldridge/HikariCP/wiki/About-Pool-Sizing (확인 2026-12-04). 소제목이 식 그대로 `connections = ((core_count * 2) + effective_spindle_count)`.
- 조건(원문에서): PostgreSQL 프로젝트가 "as a starting point"로 낸 식이다. "Core count should not include HT threads, even if hyperthreading is enabled." "Effective spindle count is zero if the active data set is fully cached." SSD에 대해서는 "There hasn't been any analysis so far regarding how well the formula works with SSDs." 둘레의 값으로 바꿔 가며 시험하라고 한다.
- 같은 문서의 다른 두 말이 이 실험에 바로 닿는다: (1) 긴 트랜잭션과 짧은 트랜잭션이 섞인 시스템은 어떤 풀로도 맞추기 어렵고, **풀 인스턴스 둘로 나누는 것**이 도움이 된다(task 05의 근거). (2) 풀 잠김(한 스레드가 연결을 여럿 쥠)의 최소 크기 식 `Tn × (Cm − 1) + 1` — 최적이 아니라 최소.
- 식이 처음 실린 PostgreSQL 위키("Number Of Database Connections")는 **열지 않았다** — 확인하지 못함.
- 이 실험의 해석: 컨테이너에서 `core_count`는 `cpus` 제한(CFS 몫)이지 코어가 아니다. 데이터가 페이지 캐시에 다 들어가면 `effective_spindle_count` = 0. README의 "코어 수 x 2 + 1" 조건이 이 식을 그대로 옮긴 것이다.

### 2-3. Micrometer로 나오는 풀 지표 (HikariCP 7.1.0 `MicrometerMetricsTracker`에서 읽음)

| 이름 | 종류 | 뜻(소스의 description과 기록하는 곳) |
|---|---|---|
| `hikaricp.connections.acquire` | Timer | "Connection acquire time". `getConnection` 시작부터 연결을 받기까지(ns로 기록). **타임아웃으로 실패한 대기도 같은 타이머에 들어간다**(`recordBorrowTimeoutStats`) — count = 성공 + 실패 |
| `hikaricp.connections.usage` | Timer | "Connection usage time". 빌린 때부터 돌려줄 때까지(**ms로 기록** — 1ms 아래는 0). 쿼리 시간이 아니라 **쥐고 있던 시간**(task 06의 외부 호출이 여기에 든다) |
| `hikaricp.connections.creation` | Timer | 새 연결을 만드는 데 걸린 시간 |
| `hikaricp.connections.timeout` | Counter | 연결 대기 상한을 넘긴 수 |
| `hikaricp.connections` | Gauge | 전체 연결 수 |
| `hikaricp.connections.active` | Gauge | 빌려 간 연결 수 |
| `hikaricp.connections.idle` | Gauge | 쉬는 연결 수 |
| `hikaricp.connections.pending` | Gauge | "Pending threads" — `ConcurrentBag`의 `waiters`(연결을 찾는 중인 스레드 수). 공유 목록을 훑는 짧은 순간에도 1이 된다 |
| `hikaricp.connections.max` · `.min` | Gauge | 설정값 |

- 태그: `pool` = 풀 이름(기본 `HikariPool-1`, `HikariConfig`의 접두사 `"HikariPool-"`). Boot 문서: "Each metric is tagged by the name of the pool (you can control it with `spring.datasource.name`)". Boot는 이와 별도로 `jdbc.connections.*`(active, idle, max, min) 게이지도 붙인다 — https://docs.spring.io/spring-boot/reference/actuator/metrics.html (Spring Boot 4.2.0, 확인 2026-12-04).
- 묶는 곳: Boot 4.2.0 `spring-boot-jdbc`의 `DataSourcePoolMetricsAutoConfiguration.HikariDataSourceMeterBinder`가 **모든 `DataSource` 빈**에 `MicrometerMetricsTrackerFactory`를 건다(풀을 둘로 나누는 task 05에서도 각 풀이 따로 잡힌다 — 단, 이미 지표 추적기가 걸린 풀은 건너뛴다).
- 단위: 등록기가 없으면 Boot가 메모리 등록기(`SimpleMeterRegistry`)를 쓴다("automatically used as a fallback if no other registry is configured" — 위 Boot 문서). Micrometer 1.18.0 소스: `SimpleMeterRegistry.getBaseTimeUnit()` = **SECONDS**, `SimpleConfig` 기본 `mode` = **CUMULATIVE**, `step` = **1분**. 그래서 Actuator에서 타이머는 `COUNT`, `TOTAL_TIME`(초), `MAX`(초)로 나온다. `MAX`는 시간 창 최댓값이라 창 동안 새 값이 없으면 0으로 돌아간다(https://docs.micrometer.io/micrometer/reference/concepts/timers.html, 1.18.0).
- **분위수는 기본으로 없다** — 요청별 연결 대기 시간의 분포를 보려면 (가) 누적 `COUNT`·`TOTAL_TIME`을 짧은 주기로 떠서 구간 평균을 내거나 (나) 앱이 요청마다 연결을 얻은 시각을 직접 기록한다(아래 9절).
- Actuator에서 읽는 법(같은 Boot 문서): 끝점은 기본으로 열려 있지 않다(`management.endpoints.web.exposure.include`에 `metrics`). `/actuator/metrics/hikaricp.connections.acquire?tag=pool:HikariPool-1` — `tag=KEY:VALUE`로 좁히고, 맞는 계량기가 여럿이면 값은 **합**이다.

**권하는 안**: Hikari 기본 그대로 + 여덟 값을 모두 설정에 명시(기본과 같아도)하고, 떠 있는 `HikariDataSource`에서 읽어 실행 기록에 남긴다(통신 실험 `ChainLinkConfiguration.kt:250`의 방식). 지표는 Micrometer의 `hikaricp.*`를 쓰고, 연결 대기와 쥔 시간은 요청별 기록으로도 남긴다(9절).

---

## 3. DB 접근 — `JdbcClient` (spring-jdbc 7.1.0, Boot 자동 구성)

**정말 필요한가**: 명세가 정했다(ORM 동작을 섞지 않는다). `spring-boot-starter-jdbc`(④).

### 3-1. `@Transactional(timeout)`이 쿼리 타임아웃이 되는 길 (spring-jdbc·spring-tx 7.1.0 소스에서 따라감)

1. `DataSourceTransactionManager.doBegin`: 먼저 `obtainDataSource().getConnection()`으로 **연결을 얻고**, 그다음 `determineTimeout(definition)`의 값을 `ConnectionHolder.setTimeoutInSeconds`로 건다 → **트랜잭션 타임아웃의 시계는 연결을 얻은 뒤부터 돈다. 풀에서 기다린 시간은 들지 않는다.**
2. `JdbcTemplate.applyStatementSettings` → `DataSourceUtils.applyTimeout(stmt, dataSource, queryTimeout)`: 트랜잭션에 타임아웃이 있으면 "Remaining transaction timeout overrides specified value" — `stmt.setQueryTimeout(holder.getTimeToLiveInSeconds())`. 없으면 `JdbcTemplate`의 `queryTimeout`.
3. `ResourceHolderSupport.getTimeToLiveInSeconds`: 남은 시간을 **초 단위로 올림**하고, 이미 0 이하면 `setRollbackOnly()` 후 `TransactionTimedOutException`.
4. 그래서: (가) 남은 시간이 초로 올림되어 1초 아래의 정밀도가 없다. (나) 쿼리 사이에 한 일(외부 호출, `sleep`)은 끊지 않는다 — **다음 문장을 시작할 때** 시한이 지났으면 예외가 난다. task 06(연결을 쥔 채 외부 호출)에서 트랜잭션 타임아웃은 외부 호출 자체를 끊지 못한다. (다) 실제 끊기는 드라이버의 쿼리 타임아웃(4-3절)이 한다.

### 3-2. `spring.jdbc.template.query-timeout`이 `JdbcClient`에도 걸리나

- **걸린다.** Boot 4.2.0 `JdbcClientAutoConfiguration`은 `JdbcClient.create(NamedParameterJdbcTemplate)`로 만들고, 그 `NamedParameterJdbcTemplate`은 자동 구성된 `JdbcTemplate`(`JdbcTemplateConfiguration`)을 감싼다. 그 `JdbcTemplate`에 `template.getQueryTimeout()`이 있으면 `setQueryTimeout((int) …getSeconds())`.
- 숨은 기본값: 설정 기본 없음("Default is to use the JDBC driver's default configuration" — `spring-boot-jdbc-4.2.0.jar`의 `spring-configuration-metadata.json`). **`getSeconds()`로 잘라 쓰므로 `500ms`를 주면 0(= 타임아웃 없음)이 된다.** 단위 없이 주면 초.
- 문장 단위로는 `JdbcClient.StatementSpec.withQueryTimeout(int queryTimeout)`(초)이 있다(spring-jdbc 7.1.0 `JdbcClient`).
- 1초 아래로 끊으려면: (가) `SET LOCAL statement_timeout = '500ms'`(트랜잭션 안, 서버에서 끊음) (나) pgjdbc의 비표준 `PgStatement.setQueryTimeoutMs(long)`(소스에 있음 — `PGStatement` 인터페이스에는 없음) (다) 역할·DB 단위 `ALTER ROLE … SET statement_timeout`. task 04의 계약에서 고른다.

**권하는 안**: `JdbcClient` + `@Transactional`. 끊기 장치 셋은 task 04에서 하나씩 켜고, 켠 값은 떠 있는 객체(`JdbcTemplate.getQueryTimeout()`, 세션의 `SHOW statement_timeout`)에서 읽어 기록한다.

---

## 4. PostgreSQL 18 · pgjdbc 42.7.14

**정말 필요한가**: 판정의 바탕. 통신 실험과 같은 이미지.

- 판: **`postgres:18.7`** — Docker Hub 태그 API의 18.x 목록 `18.0 … 18.4, 18.6, 18.7`(18.7 갱신 2026-11-26) — 최신과 같다. 공식 이미지는 `debian:trixie-slim` 위, `PG_VERSION 18.7-1.pgdg13+5`, `postgresql-18-jit`를 함께 깐다(docker-library `18/trixie/Dockerfile`, 확인 2026-12-04).
- **18에서 데이터 위치가 바뀌었다**: `PGDATA=/var/lib/postgresql/18/docker`, `VOLUME /var/lib/postgresql`(같은 Dockerfile의 주석 "in 18+, PGDATA has changed"). 통신 실험의 `pgdata:/var/lib/postgresql`(`compose.yaml:52`)이 맞는 꼴이다. 복제본(5절)에서도 이 경로를 쓴다.

### 4-1. 서버 기본값 (PostgreSQL 18 문서)

| 설정 | 기본 | 출처 | 이 실험에서 |
|---|---|---|---|
| `max_connections` | 보통 **100**(initdb가 커널 설정을 보고 줄일 수 있다) | runtime-config-connection | 명시. task 08에서 "거절"을 보려면 작게 |
| `superuser_reserved_connections` · `reserved_connections` | 3 · 0 | 같음 | 기록 |
| `statement_timeout` | **0(꺼짐)**, 단위 없으면 ms. 명령이 서버에 도착한 때부터. 확장 프로토콜에서는 Parse/Bind/Execute/Describe가 오면 시작, Execute·Sync로 끝 | runtime-config-client | 베이스라인은 꺼짐(README). task 04 |
| `lock_timeout` | 0 | 같음 | 읽기 실험이라 영향 작음. 명시 |
| `idle_in_transaction_session_timeout` | 0 | 같음 | task 06에서 볼 후보 |
| `transaction_timeout` | 0 — **있다**(18 문서에 있음). 명시 트랜잭션과 문장 하나짜리 암묵 트랜잭션 둘 다. `statement_timeout`·`idle_in_transaction_session_timeout`보다 짧거나 같으면 긴 쪽은 무시. 넘으면 **세션을 끊는다** | 같음 | task 04의 "트랜잭션 타임아웃"을 서버 쪽에서 거는 선택지 |
| `idle_session_timeout` | 0. 풀러를 거치는 연결에 걸지 말라는 경고 | 같음 | 꺼 둔다 |
| `shared_buffers` | 보통 **128MB** | runtime-config-resource | 명시. 표의 크기를 이보다 크게 하면 훑기가 페이지 캐시(컨테이너 메모리)에 기댄다 |
| `work_mem` | 4MB | 같음 | 기록 |
| **`max_parallel_workers_per_gather`** | **2** (`max_parallel_workers` 8, `max_worker_processes` 8) | 같음 | **숨은 기본값** — 느린 조회 하나가 병렬 워커 둘을 더 띄워 CPU를 3배 쓴다. 연결 수로는 보이지 않는다. 명시하고 조건에 따라 0/2를 고정 |
| **`jit`** | **on**, `jit_above_cost` 100000 | runtime-config-query | **숨은 기본값** — 큰 훑기는 JIT 컴파일 시간이 첫 실행 지연에 섞인다. 명시 |
| `io_method`(18 새로) | `worker`, `io_workers` 3 | runtime-config-resource | 기록 |
| `min_parallel_table_scan_size` | 8MB | runtime-config-query | 기록 |

- `pg_stat_statements` 켜는 법(https://www.postgresql.org/docs/18/pgstatstatements.html): `shared_preload_libraries = 'pg_stat_statements'`(재시작 필요) + `compute_query_id`가 `auto`/`on` + 데이터베이스마다 `CREATE EXTENSION pg_stat_statements`. Compose에서는 `command: postgres -c shared_preload_libraries=pg_stat_statements …`와 `docker-entrypoint-initdb.d`의 SQL 한 줄. `pg_stat_statements.track` 기본 `top`. 비우기: `pg_stat_statements_reset(userid, dbid, queryid, minmax_only)` — 인자 없으면 전부.
- 판 18의 칸(위 문서): `calls`, `total_exec_time`·`min/max/mean/stddev_exec_time`(**ms**), `plans`·`*_plan_time`, `rows`, `shared_blks_hit/read/dirtied/written`, `local_*`, `temp_*`, `shared_blk_read_time`·`shared_blk_write_time`(ms — `track_io_timing`이 켜져야 값이 찬다), `wal_records/fpi/bytes`, `wal_buffers_full`, `jit_*`, **`parallel_workers_to_launch`·`parallel_workers_launched`**, `stats_since`·`minmax_stats_since`. (`generic_plan_calls`는 이 문서에 없다.)
- `pg_stat_activity`(monitoring-stats): `state` = `starting`, `active`, `idle`, `idle in transaction`, `idle in transaction (aborted)`, `fastpath function call`, `disabled`. `wait_event_type` = Activity, BufferPin, Client, Extension, InjectionPoint, IO, IPC, Lock, LWLock, Timeout. 시각 칸 `query_start`, `xact_start`, `state_change`, `backend_type`(병렬 워커는 `parallel worker`로 따로 보인다 — 연결 수를 셀 때 `client backend`만 센다).

### 4-2. pgjdbc 42.7.14 기본값 (소스 jar의 `PGProperty`)

| 속성 | 기본 | 이 실험에서 |
|---|---|---|
| `socketTimeout` | **0(무한)**, 초 | 명시. 느린 쿼리를 소켓에서 끊지 않는다(쿼리 타임아웃과 섞이지 않게) |
| `connectTimeout` | **10**초 | 명시 |
| `loginTimeout` | 0 — 그러나 **Hikari가 덮어쓴다**(2-1절: `connectionTimeout`에서 계산) | 떠 있는 값 기록 |
| `queryTimeout` | 0(초) — 연결 속성으로 주는 기본 쿼리 타임아웃 | 쓰지 않는다(끊기는 3절의 경로로) |
| `cancelSignalTimeout` | 10초 | 기록 |
| `prepareThreshold` | **5** — 같은 문장을 다섯 번 쓰면 이름 있는 서버 측 문장으로 바꾼다(https://jdbc.postgresql.org/documentation/server-prepare/). 0이면 끈다 | 8절 PgBouncer와 맞물린다 |
| `preparedStatementCacheQueries` | 256 | 기록 |
| `tcpKeepAlive` | false | 기록 |

- **쿼리 취소가 서버에 가는 길**(소스): `PgStatement.setQueryTimeout` → 실행 때 `startTimer()`가 연결의 타이머에 취소 작업을 건다 → 시간이 되면 `cancel()` → `QueryExecutorBase.sendQueryCancel()`이 **새 TCP 연결을 열어** `CancelRequest(pid, 비밀 키)`를 보낸다(`cancelSignalTimeout` 적용). 서버는 그 백엔드의 문장을 끊고 클라이언트는 SQLState **57014**(`PSQLState.QUERY_CANCELED`)를 받는다. 연결 자체는 살아 풀로 돌아간다(2-1절, Hikari가 버리지 않음).
- 그래서: 취소에는 연결이 하나 더 잠깐 든다(`max_connections`에 닿은 상황에서는 취소도 실패할 수 있다 — 확인하지 못함, task 04에서 본다). PgBouncer를 거치면 취소 요청도 PgBouncer가 받아 넘긴다(8절).

**권하는 안**: `postgres:18.7` + `pg_stat_statements`. 숨은 기본값(`max_connections`, 타임아웃 넷, `shared_buffers`, 병렬 워커, `jit`)을 `command`의 `-c`로 명시하고, 실행마다 `SHOW ALL`(또는 `pg_settings`)을 기록에 남긴다. pgjdbc는 Boot 관리 판 그대로, 위 표의 값을 JDBC URL에 명시.

---

## 5. 읽기 복제본 (task 07)

**정말 필요한가**: task 07에서만. 새 소프트웨어는 없다 — 같은 `postgres:18.7` 이미지를 하나 더 띄운다(⑤).

| 선택지 | 장점 | 단점 |
|---|---|---|
| **(가) 공식 이미지 둘 + `pg_basebackup -R`** | 새 이미지 없음. 설정이 다 보인다 | 복제본의 시작 명령을 직접 짜야 한다(빈 데이터 디렉터리면 베이스 백업을 받은 뒤 서버 시작) |
| (나) 복제를 내장한 제3자 이미지 | 환경 변수 몇 개로 끝 | 숨은 설정이 많고, 공식 이미지와 판·빌드가 달라진다 — 대조가 흐려진다. 널리 쓰이던 한 배포처는 공개 태그 목록이 비어 있었다(Docker Hub API, 12-04) |

가장 작은 구성(공식 문서에서 확인한 조각들):

- 주(primary): `wal_level` 기본 **`replica`**(runtime-config-wal — "enough data to support WAL archiving and replication, including running read-only queries on a standby"), `max_wal_senders` 기본 10, `max_replication_slots` 기본 10 → 기본값으로 된다. 더할 것: 복제 역할(`CREATE ROLE … REPLICATION LOGIN`)과 `pg_hba.conf`의 `host replication <역할> all scram-sha-256` 한 줄. 공식 이미지의 엔트리포인트는 `host all all all <방식>`만 덧붙이고(`docker-entrypoint.sh`의 `pg_setup_hba_conf`), `all`은 복제 연결에 맞지 않는다 → initdb 스크립트로 한 줄 더한다.
- 복제본: 데이터 디렉터리가 비어 있으면 `pg_basebackup -h primary -D "$PGDATA" -X stream -C -S <슬롯> -R` 뒤 `postgres` 시작. `-R`은 `standby.signal`을 만들고 연결 설정(그리고 슬롯 이름)을 `postgresql.auto.conf`에 적는다. `-X stream`이 기본이고 복제 연결 둘을 쓴다(https://www.postgresql.org/docs/18/app-pgbasebackup.html).
- 복제본의 `max_connections`는 **주와 같거나 커야** 질의를 받는다(runtime-config-connection). `hot_standby` 기본 on.
- **숨은 기본값**: `max_standby_streaming_delay` 기본 **30초** — 복제본의 긴 조회가 주에서 온 WAL(예: VACUUM의 정리)과 부딪히면 30초 뒤 **조회가 취소된다**. `hot_standby_feedback` 기본 off(runtime-config-replication). 느린 조회를 복제본으로 보내는 task 07에서 "취소된 조회"가 이 값에서 나올 수 있다 — 명시하고 기록.
- 적재(10절)는 복제본을 붙이기 **전에** 하거나, 복제본을 새로 받는다 — 대량 적재의 WAL을 복제본이 따라가는 시간이 측정에 섞이지 않게(populate 문서도 대량 적재 뒤 베이스 백업을 새로 받는 편이 빠를 수 있다고 한다).

복제 지연을 재는 곳:

- 주의 `pg_stat_replication`: `write_lag`·`flush_lag`·`replay_lag`(interval) — "Time elapsed between flushing recent WAL locally and receiving notification that this standby server has written / flushed / applied it". **WAL이 없으면 마지막 값을 잠깐 보이다 NULL이 되고**, 따라잡은 뒤에도 0이 아니라 마지막 WAL 위치의 왕복 시간을 보인다(monitoring-stats).
- 복제본의 `pg_last_xact_replay_timestamp()`: 마지막으로 재생한 트랜잭션이 **주에서** 커밋된 시각. `now() - pg_last_xact_replay_timestamp()`는 쓰기가 없으면 계속 커진다(지연이 아니라 한가함). 함께 `pg_last_wal_receive_lsn()`·`pg_last_wal_replay_lsn()`(functions-admin).
- "방금 쓴 행이 복제본에서 안 보이는 순간"(설계 문서 단계 9)은 위 뷰가 아니라 앱이 쓴 뒤 복제본에서 읽어 보는 탐침으로 잰다 — 새 의존성 없음.

**권하는 안**: (가). 구성 파일은 compose의 프로필(`replica`)로 두어 task 01~06에는 뜨지 않게 한다.

---

## 6. PgBouncer (task 08)

**정말 필요한가**: task 08에서만(질문 7). 앱 풀만으로는 "서버 수 × 풀 크기"를 묶을 수 없다는 것이 질문이라 대체물이 없다.

- 판: **1.26.1**(GitHub API `pgbouncer/pgbouncer/releases/latest` → `pgbouncer_1_26_1`, 2026-10-14. 변경 기록: 보안 수정 셋 — https://www.pgbouncer.org/changelog.html).
- **공식 Docker 이미지는 없다**: Docker Hub의 `library/pgbouncer`는 "object not found"(태그 API, 12-04).

| 선택지 | 장점 | 단점 |
|---|---|---|
| **(가) `postgres:18.7` 위에 `apt-get install pgbouncer`로 짓는다** | 공식 이미지에 이미 PGDG 저장소가 걸려 있다(Dockerfile의 `apt.postgresql.org … trixie-pgdg`). PGDG에 `pgbouncer 1.26.1-1.pgdg13+1`이 있다(`trixie-pgdg/main/binary-amd64/Packages`, 12-04). 기반 이미지가 DB와 같다 | Dockerfile 몇 줄과 설정 파일(`pgbouncer.ini`, `userlist.txt`)을 직접 쓴다. 이미지가 크다 |
| (나) 커뮤니티 이미지 `edoburu/pgbouncer` | 가장 많이 쓰인다. `v1.26.1-p0`(2026-10-19). 소스에서 짓는다(Alpine 3.24, Dockerfile `ARG VERSION=1.26.1`) | 개인·커뮤니티 관리. 엔트리포인트가 환경 변수로 설정 파일을 만들며 **자기 기본값을 넣는다**: `auth_type` md5, `ignore_startup_parameters = extra_float_digits`, `admin_users` postgres(`entrypoint.sh`) |
| (다) 소스 tarball에서 직접 짓기 | 판을 정확히 고정 | 빌드 의존성(libevent, openssl)을 관리 |

- 풀링 방식(https://www.pgbouncer.org/config.html): `session` — 클라이언트가 끊을 때 서버 연결을 돌려줌(**기본**). `transaction` — 트랜잭션이 끝날 때. `statement` — 문장이 끝날 때, 여러 문장 트랜잭션 불가.
- 기본값(같은 문서): `max_client_conn` **100**, `default_pool_size` **20**, `min_pool_size` 0, `reserve_pool_size` 0, `max_db_connections` **0(무제한)**, `max_user_connections` 0, `server_idle_timeout` 600s, `server_lifetime` 3600s, `query_wait_timeout` **120s**, `cancel_wait_timeout` 10s, `max_prepared_statements` **200**.
- **트랜잭션 풀링에서 prepared statement**: 프로토콜 수준의 이름 있는 문장은 1.21.0(2023-10-16)부터 `max_prepared_statements`를 0이 아닌 값으로 두면 되고, **1.24.0(2025-01-10)부터 기본 200으로 켜져 있다**(changelog). SQL 수준 `PREPARE`/`DEALLOCATE`, `SET`/`RESET`, `LISTEN`, 세션 advisory lock 등은 트랜잭션 풀링에서 "Never"(https://www.pgbouncer.org/features.html). pgjdbc는 `prepareThreshold`(기본 5)를 넘으면 이름 있는 서버 측 문장을 쓰므로 → **1.26.1 기본값이면 pgjdbc 기본 그대로 된다.** `max_prepared_statements=0`이면 `prepareThreshold=0`으로 꺼야 한다. 어느 쪽인지 실행 기록에 남긴다.
- 숨은 기본값: `query_wait_timeout` 120s(앱 Hikari의 30s보다 길다 — 앱 쪽에서 먼저 끊긴다), 앱의 `SET`(예: 3절의 `SET LOCAL statement_timeout`은 트랜잭션 안이라 괜찮다, 세션 `SET`은 다른 클라이언트로 샌다).
- `SHOW POOLS`의 칸(https://www.pgbouncer.org/usage.html): `database`, `user`, `cl_active`, `cl_waiting`, `cl_active_cancel_req`, `cl_waiting_cancel_req`, `sv_active`, `sv_active_cancel`, `sv_being_canceled`, `sv_idle`, `sv_used`, `sv_tested`, `sv_login`, `maxwait`(가장 오래 기다린 클라이언트의 초), `maxwait_us`, `pool_mode`, `load_balance_hosts`. `SHOW STATS`의 `total_wait_time`·`avg_wait_time`(µs) — task 08에서 "PgBouncer 앞에서 기다린 시간"을 이것으로 가른다.

**권하는 안**: (가) — 기반을 DB 이미지와 같게 두고 설정 파일을 모두 우리 것으로. 방식은 `transaction`, 기본값과 같은 값도 `pgbouncer.ini`에 모두 적는다. compose 프로필(`pgbouncer`)로 task 08에만 띄운다.

---

## 7. 서버 스레드 — Tomcat(플랫폼) 기본, 가상 스레드는 조건 하나

**정말 필요한가**: 내장 서버는 `spring-boot-starter-webmvc`에 딸려 온다. 정할 것은 값과 조건이다.

- Boot 4.2.0 기본(`spring-boot-tomcat-4.2.0.jar`의 메타데이터, 12-04): `server.tomcat.threads.max` **200**("Doesn't have an effect if virtual threads are enabled"), `threads.min-spare` 10, `accept-count` 100(스레드가 다 찼을 때 들어오는 연결의 대기열 — OS 백로그), `max-connections` 8192, `connection-timeout` 기본 없음, **`threads.max-queue-capacity` 2147483647**. 통신 실험은 앞의 다섯을 명시했다(`chain-link.yml:9-13`) — **실행기의 작업 큐 상한(`max-queue-capacity`)은 명시하지 않았다**. 이 값이 사실상 무한이라 스레드가 다 차면 요청이 거절되지 않고 실행기 큐에 쌓인다. 이 실험은 이 값도 명시해 기록한다.
- `spring.threads.virtual.enabled` 기본 false(`spring-boot-autoconfigure-4.2.0.jar` 메타데이터).

| 선택지 | 연결 풀 대기에 주는 영향 |
|---|---|
| **플랫폼 스레드(기본)** | 연결을 기다리는 스레드가 Tomcat 스레드 200을 붙잡는다. 풀 대기(`pending`)는 많아야 200, 그 위는 Tomcat 큐에 쌓여 Hikari 지표에 보이지 않는다 — "요청 스레드까지 묶이면 DB를 안 쓰는 API도 느려진다"(설계 1.4)가 여기서 생긴다 |
| 가상 스레드 | 스레드 수 상한이 없어 **기다림이 모두 Hikari 대기로 옮겨 간다**(`pending`이 들어온 요청 수만큼 커진다). DB를 안 쓰는 API는 덜 묶이지만, 연결 대기 상한까지 기다리는 요청 수가 커진다 |

- 가상 스레드와 HikariCP: 7.1.0 CHANGES의 "avoid virtual-thread yield spin in ConcurrentBag"(2-1절)이 공식 언급이다. "pinning"이라는 말을 쓴 HikariCP 공식 문서는 **찾지 못했다**. JDK 25에서는 JEP 491로 `synchronized` 때문의 묶임이 거의 없다(1절). pgjdbc 42.7.14의 `QueryExecutorImpl`은 `ResourceLock`(재진입 잠금)을 쓰고 `synchronized`는 내부 캐시 두 곳에만 남아 있다(소스).
- **권하는 안**: 기본은 플랫폼 스레드(통신 실험과 같은 `VIRTUAL_THREADS` 환경 변수 하나로 켬). README "잴 것"의 "서블릿 스레드(또는 가상 스레드)"는 **task 02에서 가상 스레드를 한 조건으로 더 재는 것**을 권한다 — 새 의존성 없이 H3("느린 조회는 그 사용자만 느리게 한다")의 답이 스레드 방식에 따라 갈리는지 보인다. 넣을지는 사용자에게 묻는다(끝 절).
- 스레드 지표: Boot의 `tomcat.threads.busy`·`current`·`config.max`는 Actuator로 읽을 수 있지만, 스레드가 다 차면 Actuator를 묻는 요청도 같은 스레드를 기다린다(통신 실험 `docs/dependencies.md:103`이 겪은 것). 9절의 앱 안 표본이 이것을 피한다.

---

## 8. 부하 — k6 v2.4.0

**정말 필요한가**: 예, 이미 있음(②). 이 컴퓨터의 `k6 version` = `k6 v2.4.0 (commit/dd9395906d, go1.26.11, linux/amd64)` — 통신 실험이 고정한 줄(`scripts/lib.sh:8`)과 같다. GitHub API의 최신도 `v2.4.0`(2026-11-12).

- 한 스크립트에서 "일정한 도착률 + 느린 요청 N건"(https://grafana.com/docs/k6/latest/using-k6/scenarios/ — 공통 옵션 `startTime` 기본 `"0s"`, `gracefulStop` 기본 `"30s"`, `exec` 기본 `"default"`, `env`, `tags`):
  ```js
  export const options = {
    scenarios: {
      fast: { executor: 'constant-arrival-rate', rate: 200, timeUnit: '1s', duration: '60s',
              preAllocatedVUs: 400, maxVUs: 400, exec: 'fast' },
      slow: { executor: 'per-vu-iterations', vus: N, iterations: 1, startTime: '20s',
              maxDuration: '120s', exec: 'slow' },
    },
  };
  ```
  `constant-arrival-rate`의 `timeUnit` 기본 `"1s"`, `maxVUs` 기본 = `preAllocatedVUs`, VU가 모자라면 그 도착률을 지키지 못한다(executors/constant-arrival-rate). `per-vu-iterations`로 N건이 같은 순간에 나가는지는 task 01에서 시각 기록으로 확인한다(통신 실험은 무리 지은 도착을 `exec.scenario.startTime` + `sleep`으로 맞췄다 — `docs/dependencies.md:140-144`). `per-vu-iterations` 실행기의 옵션 표는 이번에 **열지 않았다** — 확인하지 못함.
- 요청 타임아웃 기본: `Params.timeout` **60s**("Default timeout is 60 seconds") — https://grafana.com/docs/k6/latest/javascript-api/k6-http/params/. 통신 실험처럼 요청마다 명시한다. 느린 API의 요청은 느린 조회 시간보다 길게, 빠른 API는 짧게 — 어느 쪽이 먼저 끊는지(k6, Tomcat, Hikari, DB)를 실행 기록에 남긴다.
- `discardResponseBodies` 기본 false. 느린 API가 많은 행을 돌려주면 k6의 응답 받기가 시간에 섞인다 — 느린 API는 `count(*)`나 몇 행만 돌려주게 짜는 것을 권한다(재려는 것은 DB의 훑기).

**권하는 안**: k6 v2.4.0 + 이 저장소에 새로 짠 스크립트(명세). 판 줄과 sha256 대조는 통신 실험의 방식을 그대로 짠다(코드는 옮기지 않고 새로 짠다).

---

## 9. 지표 표본 수집

**정말 필요한가**: 예(명세 2절 "풀과 DB의 지표 표본"). 무엇으로 할지가 남았다.

| 선택지 | 장점 | 단점 |
|---|---|---|
| (가) 밖에서 Actuator를 주기적으로 긁는 스크립트 | 새 의존성 없음(Actuator는 Boot) | **재려는 순간에 빠진다** — 플랫폼 스레드가 다 차면 Actuator 요청도 기다린다(7절). `management.server.port`로 관리 포트를 따로 두면 피할 수 있다는 것은 **확인하지 못함**(별도 스레드 풀인지 문서에서 보지 못했다 — task 01에서 실측). 분위수 없음 |
| (나) Prometheus + `micrometer-registry-prometheus` | 표준 꼴, 알림 규칙(task 09)이 그대로 된다 | 새 의존성 둘과 컨테이너 하나. 긁는 요청이 (가)와 같은 문제를 갖는다. 긁는 주기(보통 수 초)가 풀 대기의 짧은 봉우리를 놓친다. 지금 판 v3.16.0(GitHub API, 2026-11-05) |
| **(다) 앱 안의 표본 스레드 + 끝점, 그리고 요청별 기록** | 통신 실험이 쓴 방식(`docs/dependencies.md:100-105`): 데몬 플랫폼 스레드 하나가 짧은 주기(예: 100ms)로 `HikariPoolMXBean`(active, idle, pending, total)과 Tomcat 실행기를 읽어 메모리에 적고, 부하가 끝난 뒤 받는다. 스레드가 다 차도 계속 뜬다. 요청별로 "연결을 달라고 한 시각·받은 시각·돌려준 시각·쿼리 시작/끝"을 남기면 **연결 대기와 쿼리 실행을 요청마다 가를 수 있다**(명세 2절 첫 불변식, 가정 1) | 직접 짠다. 측정 도구가 측정 대상(CPU)을 조금 쓴다 |
| DB 쪽 | `pg_stat_activity`·`pg_stat_statements`·`pg_stat_replication`·`SHOW POOLS`를 실행 스크립트가 `psql`로 주기 조회 — 새 의존성 없음(이미지에 `psql`) | 조회가 DB 연결 하나를 쓴다 — `max_connections` 계산에 넣는다 |

- **권하는 안**: (다) + DB 쪽 `psql` 표본. Micrometer `hikaricp.*`는 같은 값을 다른 길로 읽는 대조로 쓴다(Actuator `metrics`를 열되 표본의 주 경로로 쓰지 않는다).
- task 09(알아차리는 지표)에 Prometheus가 필요한가: **없이 된다** — 알림 규칙("`pending` > 0이 5초 이어지면")을 분석기가 표본 시계열에 그대로 적용해 "장애를 넣은 시각 → 규칙이 참이 된 시각"을 센다. 단점: 실제 알림 체계의 긁는 주기·평가 주기·`for` 지연이 빠진다. 그 지연까지 재려면 task 09에서 Prometheus를 들인다 — 그때 메인이 덜 만드는 순서로 다시 정하고 기록한다(명세 7절).

---

## 10. 데이터 적재 (수백만 행)

**정말 필요한가**: 예(느린 API의 전체 훑기). 새 의존성 없음.

| 선택지 | 장점 | 단점 |
|---|---|---|
| **(가) 서버 안 `INSERT … SELECT … FROM generate_series(1, N)`** | 파일 없음, 클라이언트 왕복 없음, 값이 식에서 정해져 매번 같다(난수 대신 `hashtext`·`%` 같은 결정적 식) | 큰 트랜잭션 하나 — WAL이 한꺼번에 난다 |
| (나) `COPY … FROM` 파일 | 문서가 권하는 가장 빠른 적재("Use COPY to load all the rows in one command") | 파일을 만들고 옮겨야 한다(서버에서 잴 때 파일을 보낸다) |
| (다) 앱에서 JDBC 배치 | 앱 코드로 | 느리다, 측정 대상인 풀을 적재가 쓴다 |

- 적재의 차례(https://www.postgresql.org/docs/18/populate.html): 표를 만들고 → 적재 → 그다음 인덱스(기본키), 그리고 **`ANALYZE`**("strongly recommended … This includes bulk loading"). 복제본을 쓰는 실행은 적재 뒤에 베이스 백업(5절).
- 숨은 효과(일반 지식 — 문서로 확인하지 못함): 적재 직후 첫 훑기가 힌트 비트를 써 페이지를 더럽힌다 → 첫 실행에만 쓰기가 섞인다. 적재 뒤 `VACUUM (ANALYZE)`와 예열 실행으로 없앤다. 데이터는 `docker-entrypoint-initdb.d`가 아니라 적재 스크립트(띄운 뒤 한 번, 행 수 확인)로 넣기를 권한다 — initdb 단계는 임시 서버(소켓만)에서 돌아 헬스체크와 엉킨다(통신 실험 `compose.yaml:54`의 주석이 같은 문제를 다룬다).
- 표의 크기와 메모리: `shared_buffers` 128MB(4-1절)와 컨테이너 `mem_limit`(페이지 캐시)에 대해 표가 어디에 들어가는지가 "느린 조회의 시간"을 정한다 — 행 수와 표 크기(`pg_total_relation_size`)를 실행 기록에 남긴다.

**권하는 안**: (가). 행 수 N은 task 01에서 느린 API가 원하는 시간(예: 수 초)이 되도록 정해 알린다.

---

## 11. 테스트

- **JUnit Jupiter 6.1.3 + kotlin-test**(`kotlin-test-junit5`, `junit-platform-launcher`) — Boot BOM 관리, 통신 실험과 같다(`analyzer/build.gradle.kts:72-74`). 명세 5절: 측정 도구(분석기)는 단위 테스트, 구현자와 다른 워커가 문서에서 쓴다. 테스트 전용 Docker 대상(`Dockerfile:48-53`)도 같은 꼴.
- **Testcontainers 2.0.5**(Boot 관리): **지금은 들이지 않기를 권한다.** 분석기의 계산은 DB 없이 시험되고, DB를 포함한 경로는 "답을 아는 실행"(풀 3, 느린 5건 — 명세 2절)이 실제 PostgreSQL로 확인한다. 테스트가 컨테이너 안에서 돌면 Docker를 다시 불러야 해서(Docker-in-Docker 또는 소켓 마운트) 짓기 방식이 바뀐다. 통신 실험도 같은 까닭으로 들이지 않았다(`docs/dependencies.md:166-168`). SQL을 단위로 시험해야 한다고 테스트 워커가 판단하면 그때 다시 본다.

---

## 12. 쓰지 않을 것

| 후보 | 까닭 |
|---|---|
| JPA/Hibernate | 명세가 정함. 쓰기 지연·flush, 그리고 `open-in-view`(설계 1.3 — 응답을 다 만들 때까지 연결을 쥘 수 있다)가 "연결을 쥔 시간"을 숨긴다. task 06에서 이 현상은 `@Transactional` 안의 `sleep`으로 직접 만든다 |
| Resilience4j(Bulkhead 등) | task 05의 "동시 실행 수 제한"은 JDK `Semaphore`(③) 한 줄로 된다. 라이브러리의 기본 동작이 아니라 제한 규칙 자체를 재려는 것 |
| Spring Retry·재시도 | 이 실험의 질문에 재시도가 없다. 재시도는 통신 실험의 주제 |
| Flyway/Liquibase | 실행마다 데이터를 새로 만든다 — 판 관리가 필요 없다. `schema.sql` + `spring.sql.init.mode: always`(기본 `embedded`라 PostgreSQL에서 조용히 안 돈다 — 통신 실험 `chain-link.yml:33`) 또는 적재 스크립트가 표를 만든다 |
| Prometheus·Grafana | 9절 — task 09에서 다시 본다 |
| 다른 연결 풀(Tomcat JDBC, DBCP2) | 견줄 대상이 아니다 |
| `spring-boot-docker-compose` | 띄우기는 실행 스크립트가 한다(통신 실험과 같은 이유 — `docs/dependencies.md:24`) |
| jOOQ, Exposed | `JdbcClient`로 충분(명세) |

---

## 한눈에 보는 표

| # | 자리 | 권하는 안 | 판 |
|---|---|---|---|
| 1 | JDK·Kotlin·Boot·Gradle | 통신 실험과 같게 | Temurin 25.0.5.1+2 · Kotlin 2.4.21 · Boot 4.2.0 · Gradle 9.9.2 |
| 2 | 연결 풀 | HikariCP, 여덟 값 모두 명시, `hikaricp.*` 지표 | 7.1.0(Boot 관리) |
| 3 | DB 접근 | `JdbcClient` + `@Transactional` | spring-jdbc 7.1.0 |
| 4 | DB | `postgres:18.7` + `pg_stat_statements`, 숨은 기본값 `-c`로 명시 | 18.7, pgjdbc 42.7.14 |
| 5 | 복제본(task 07) | 공식 이미지 둘 + `pg_basebackup -R`, compose 프로필 | 18.7 |
| 6 | PgBouncer(task 08) | `postgres:18.7` 위에 PGDG 패키지로 짓기, `transaction` 방식 | 1.26.1 |
| 7 | 서버 스레드 | 플랫폼 기본, 가상 스레드는 환경 변수 하나로 켜는 조건 | Tomcat 11.0.27 |
| 8 | 부하 | k6, 시나리오 둘(도착률 + `startTime`의 N건) | v2.4.0 |
| 9 | 지표 표본 | 앱 안 표본 스레드 + 요청별 시각 기록 + `psql` 표본. Prometheus 없음 | — |
| 10 | 적재 | `generate_series`, 뒤에 기본키·`VACUUM (ANALYZE)` | — |
| 11 | 테스트 | JUnit 6.1.3 + kotlin-test. Testcontainers 없음 | — |
| 12 | 쓰지 않음 | JPA, Resilience4j, Flyway, Prometheus(지금), 다른 풀 | — |

새로 들이는 라이브러리는 없다 — 모두 Boot 스타터(`webmvc`, `jdbc`, `actuator`)와 그것이 관리하는 것, PostgreSQL 드라이버, 이미 있는 k6다. 새 **컨테이너 이미지**는 task 08의 PgBouncer 하나(직접 짓기)다.

---

## 사용자에게 물어야 할 것 (답에 따라 결과나 되돌리는 비용이 달라지는 것만)

1. **가상 스레드를 task 02의 조건으로 넣을까?** 넣으면 task 02의 실행 수가 두 배가 되고, H3의 답이 "스레드 방식에 따라 다르다"로 갈릴 수 있다. 넣지 않으면 플랫폼 스레드 하나로만 답한다(나중에 더하면 task 02를 다시 잰다).
2. **PgBouncer 이미지**: (가) DB 이미지 위에 PGDG 패키지로 직접 짓기(권함) / (나) 커뮤니티 이미지 `edoburu/pgbouncer` — (나)는 빨리 되지만 관리 주체가 개인·커뮤니티이고 엔트리포인트가 자기 기본값을 넣는다. task 08에서 바꾸면 그 task만 다시 잰다.
3. **Prometheus를 task 09 앞까지 들이지 않는 것**(권함)에 동의하는가 — task 09에서 "실제 알림 체계의 긁기·평가 지연까지 잰다"를 원하면 그때 들인다. 처음부터 들이면 task 01의 측정 도구 설계가 달라진다(표본의 주 경로가 바뀐다).

## 메인이 정해도 되는 것 (근거를 대고 정하고, 나중에 바꾸기 쉬운 것)

- 판 넷은 통신 실험과 같게(사용자 12-04 "통신 실험과 같게"). Kotlin 2.5.0·Gradle 9.9.3이 나온 것은 사실로만 적는다.
- Hikari·Tomcat·PostgreSQL·pgjdbc·PgBouncer의 숨은 기본값을 모두 설정에 명시하고 떠 있는 값을 기록(명세 2절).
- `max_parallel_workers_per_gather`·`jit`의 값(베이스라인에서 기본값 그대로 둘지 0/off로 고정할지) — task 01에서 `EXPLAIN (ANALYZE)`로 보고 정해 알린다. 단, 고른 값은 모든 task에 같게.
- 적재 방식(`generate_series`)과 행 수.
- k6 시나리오의 실행기(`per-vu-iterations` 또는 통신 실험의 `startTime` + `sleep`) — task 01에서 동시 출발을 시각 기록으로 확인하고 고른다.
- Testcontainers를 들이지 않음(테스트 워커가 필요를 보이면 다시).
- 복제본·PgBouncer를 compose 프로필로 두어 앞 task에 뜨지 않게.

## 확인하지 못한 것

- PostgreSQL 위키 "Number Of Database Connections"(풀 크기 식이 처음 실린 곳) — 열지 않았다. HikariCP 위키가 "provided by the PostgreSQL project"라고 적은 것만 확인.
- `management.server.port`로 관리 포트를 나누면 Tomcat 스레드 풀도 따로인지 — 문서에서 보지 못했다(task 01에서 실측 후보).
- JEP 491 문서는 이번에 다시 열지 않았다(통신 실험의 11-24 확인에 기댐). HikariCP가 "pinning"을 직접 언급한 공식 문서는 찾지 못했다.
- k6 `per-vu-iterations` 실행기의 옵션 표(`maxDuration` 기본 등) — 열지 않았다.
- 적재 직후 힌트 비트 쓰기, 큰 훑기의 버퍼 링(공유 버퍼를 다 쓰지 않음) — 일반 지식, 문서로 확인하지 않았다.
- `max_connections`가 다 찼을 때 pgjdbc의 취소 요청(새 연결)이 거절되는지 — task 04에서 본다.
- 공식 이미지 18.7의 initdb가 이 컴퓨터·서버의 커널에서 `max_connections`·`shared_buffers`를 기본보다 줄이는지 — 띄운 뒤 `SHOW`로 확인(Docker를 쓰지 말라는 조사 범위라 실행하지 않았다).
- 서버 쪽 판(커널, Docker, 코어 수) — 서버에 접속하지 않았다. task 10 앞에서 확인.
