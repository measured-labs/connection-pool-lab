package lab.pool

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.ConnectionHolder
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronizationManager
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

/** 요청 하나의 결과(시각 기록의 `result`). 뜻: docs/measurement.md 1절. */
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

    fun <T> run(requestId: String, endpoint: String, startUs: Long, query: (JdbcClient) -> T): DbOutcome<T> {
        inflight.incrementAndGet()
        try {
            val acquireStartUs = epochMicros()
            val connection = try {
                dataSource.connection
            } catch (e: SQLTransientConnectionException) {
                // Hikari: connection-timeout 안에 연결을 받지 못함
                return failed(requestId, endpoint, startUs, acquireStartUs, DbResult.ACQUIRE_TIMEOUT)
            } catch (e: SQLException) {
                return failed(requestId, endpoint, startUs, acquireStartUs, DbResult.ACQUIRE_ERROR)
            }
            val acquireEndUs = epochMicros()
            var queryStartUs = 0L
            var queryEndUs = 0L
            var value: T? = null
            var result = DbResult.OK
            try {
                TransactionSynchronizationManager.bindResource(dataSource, ConnectionHolder(connection))
                try {
                    queryStartUs = epochMicros()
                    value = query(jdbcClient)
                } catch (e: RuntimeException) {
                    result = DbResult.QUERY_ERROR
                } finally {
                    queryEndUs = epochMicros()
                    TransactionSynchronizationManager.unbindResource(dataSource)
                }
            } finally {
                connection.close() // 풀에 돌려준다
            }
            timings.add(
                TimingRecord(requestId, endpoint, startUs, acquireStartUs, acquireEndUs, queryStartUs, queryEndUs, epochMicros(), result.label),
            )
            return DbOutcome(result, value)
        } finally {
            inflight.decrementAndGet()
        }
    }

    private fun <T> failed(requestId: String, endpoint: String, startUs: Long, acquireStartUs: Long, result: DbResult): DbOutcome<T> {
        val now = epochMicros()
        timings.add(TimingRecord(requestId, endpoint, startUs, acquireStartUs, now, null, null, now, result.label))
        return DbOutcome(result, null)
    }
}
