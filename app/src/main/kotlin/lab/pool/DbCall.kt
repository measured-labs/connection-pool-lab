package lab.pool

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.ConnectionHolder
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.sql.Connection
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

/** 벽시계(μs). 앱, k6, PostgreSQL이 한 컴퓨터의 같은 시계를 쓴다. */
fun epochMicros(): Long {
    val now = Instant.now()
    return now.epochSecond * 1_000_000 + now.nano / 1_000
}

/**
 * 한 실행의 시계. 벽시계는 기준을 잡을 때 한 번만 읽고([Base] — 벽시계 μs와 `System.nanoTime`을 함께), 측정 기록의 시각은
 * 모두 "기준 벽시계 + 단조 시계의 경과"로 낸다 — 요청 기록의 칸 전부와 풀 표본의 `atMs`가 한 기준에서 나오므로 서로 다른
 * 요청·표본을 견주는 차는 그 사이에 벽시계가 옮겨져도(NTP 등) 흔들리지 않는다. 시각은 k6·PostgreSQL의 벽시계와 견줄 수 있다.
 * 기준은 앱이 뜰 때 한 번, 그리고 측정 기록을 비울 때(DELETE /records — 실행의 시작, [PoolSampler.reset]) 다시 잡는다.
 */
@Component
class RunClock {
    class Base(private val wallUs: Long, private val nanos: Long) {
        fun nowUs(): Long = wallUs + (System.nanoTime() - nanos) / 1_000
    }

    @Volatile
    private var base = newBase()

    fun nowUs(): Long = base.nowUs()

    /** 요청 하나의 시계 — 요청에 든 때의 기준을 끝까지 쓴다(그 사이에 기준을 다시 잡아도 한 기록 안의 칸은 한 기준). */
    fun startRequest(): RequestClock = RequestClock(base)

    fun reset() {
        base = newBase()
    }

    private fun newBase() = Base(epochMicros(), System.nanoTime())
}

/** 요청 하나의 시계: 요청에 든 때의 [RunClock.Base]와 그때의 시각([startUs]). */
class RequestClock(private val base: RunClock.Base) {
    val startUs: Long = base.nowUs()
    fun nowUs(): Long = base.nowUs()
}

/** 요청 하나의 결과(시각 기록의 `result`). 뜻: docs/measurement.md 2-2절. */
enum class DbResult(val label: String, val httpStatus: Int) {
    OK("ok", 200),
    ACQUIRE_TIMEOUT("acquire-timeout", 503),
    ACQUIRE_ERROR("acquire-error", 503),
    QUERY_ERROR("query-error", 500),
}

class DbOutcome<T>(val result: DbResult, val value: T?)

/**
 * 연결을 얻는 곳과 쿼리를 도는 곳 — 끝점은 모두 이것을 거친다(끝점을 더할 때는 [run]에 쿼리만 넘긴다).
 * 요청마다 시각 기록 한 줄을 남긴다: 연결을 달라고 한 때와 받은(또는 실패한) 때, 쿼리 시작과 끝, 연결을 돌려준 때.
 * 어떤 경로로 끝나도(연결 실패, 묶기·쿼리·돌려주기의 예외, `Error`) 한 줄을 남기고, 실패면 예외의 클래스와 SQLState를 함께 남긴다.
 *
 * 연결은 풀에서 직접 얻는다(시각을 재려고). 얻은 연결을 이 스레드에 묶어 두므로 자동 구성된 [JdbcClient]
 * (`spring.jdbc.template.*` 설정이 걸린 것)가 새 연결을 빌리지 않고 이 연결을 쓴다 — `DataSourceUtils.getConnection`이
 * 묶인 연결을 먼저 찾는다. 자동 커밋 그대로 문장 하나씩 돈다(트랜잭션은 열지 않는다).
 */
@Component
class DbCall(
    private val dataSource: DataSource,
    private val jdbcClient: JdbcClient,
    private val timings: RequestTimings,
) {
    private val inflight = AtomicInteger()

    /** 지금 이 안에 든 요청 수(GET /inflight — 실행 스크립트가 부하 뒤 0이 되기를 기다린다). */
    fun inflight(): Int = inflight.get()

    fun <T> run(requestId: String, endpoint: String, clock: RequestClock, query: (JdbcClient) -> T): DbOutcome<T> {
        inflight.incrementAndGet()
        val acquireStartUs = clock.nowUs()
        var acquireEndUs = acquireStartUs
        var queryStartUs: Long? = null
        var queryEndUs: Long? = null
        var result = DbResult.OK
        var error: Throwable? = null // 먼저 난 예외. 뒤에 난 것은 여기에 addSuppressed로 묶는다(덮지 않는다)
        var fatal: Error? = null // 어느 단계에서든 처음 난 JVM Error — 기록을 남긴 뒤 던진다
        var value: T? = null
        fun failed(e: Throwable, as_: DbResult) {
            if (error == null) {
                result = as_
                error = e
            } else {
                error!!.addSuppressed(e)
            }
            if (e is Error && fatal == null) fatal = e
        }
        try {
            val connection: Connection? = try {
                dataSource.connection
            } catch (e: Throwable) {
                // Hikari: connection-timeout 안에 연결을 받지 못하면 SQLTransientConnectionException
                failed(e, if (e is SQLTransientConnectionException) DbResult.ACQUIRE_TIMEOUT else DbResult.ACQUIRE_ERROR)
                null
            }
            acquireEndUs = clock.nowUs()
            if (connection != null) {
                queryStartUs = clock.nowUs()
                val bound = try {
                    TransactionSynchronizationManager.bindResource(dataSource, ConnectionHolder(connection))
                    true
                } catch (e: Throwable) {
                    failed(e, DbResult.QUERY_ERROR)
                    false
                }
                if (bound) {
                    try {
                        value = query(jdbcClient)
                    } catch (e: Throwable) {
                        failed(e, DbResult.QUERY_ERROR)
                    }
                    try {
                        TransactionSynchronizationManager.unbindResource(dataSource)
                    } catch (e: Throwable) {
                        failed(e, DbResult.QUERY_ERROR)
                    }
                }
                queryEndUs = clock.nowUs()
                try {
                    connection.close() // 풀에 돌려준다
                } catch (e: Throwable) {
                    failed(e, DbResult.QUERY_ERROR)
                }
            }
        } finally {
            timings.add(
                TimingRecord(
                    requestId, endpoint, clock.startUs, acquireStartUs, acquireEndUs, queryStartUs, queryEndUs, clock.nowUs(),
                    result.label, error?.javaClass?.name, sqlState(error),
                ),
            )
            inflight.decrementAndGet()
        }
        fatal?.let { throw it } // 기록은 남기고 JVM의 오류는 삼키지 않는다(앞선 예외의 suppressed여도)
        return DbOutcome(result, value)
    }

    /** 예외와 그 cause 사슬에서 처음 만나는 null이 아닌 SQLState. 없으면 null. */
    private fun sqlState(e: Throwable?): String? =
        generateSequence(e) { it.cause }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }
}
