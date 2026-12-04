package lab.pool

import com.zaxxer.hikari.HikariDataSource
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// 측정 기록: 요청별 시각 기록과 풀 표본. 둘 다 메모리에만 두고 실행 스크립트가 부하 뒤 끝점으로 받아 실행 기록에 남긴다
// (형식: docs/measurement.md 1·2절). 앱이 다시 뜨면 사라진다.

/**
 * 요청 하나(DbCall을 거친 것). 시각은 μs — 요청에 든 때의 실행 기준 벽시계 + 단조 시계의 경과(RunClock). 연결을 얻지 못했으면 query* 칸은 null.
 * 실패(`result`가 ok가 아님)면 [errorClass]는 잡은 예외의 클래스 이름, [sqlState]는 그 cause 사슬의 SQLState(없으면 null). ok면 둘 다 null.
 */
data class TimingRecord(
    val requestId: String,
    val endpoint: String,
    val startUs: Long,
    val acquireStartUs: Long,
    val acquireEndUs: Long,
    val queryStartUs: Long?,
    val queryEndUs: Long?,
    val endUs: Long,
    val result: String,
    val errorClass: String?,
    val sqlState: String?,
)

/** 단순화: 상한 없이 메모리에 쌓는다 — 실행 하나(수천 건)마다 비우는 실험용. 실행 하나가 수십만 건을 넘게 되면 상한을 둔다. */
@Component
class RequestTimings {
    private val records = ConcurrentLinkedQueue<TimingRecord>()
    fun add(record: TimingRecord) { records.add(record) }
    fun snapshot(): List<TimingRecord> = records.toList()
    fun reset() = records.clear()
}

/** 풀 표본 하나. 시각은 ms — 실행의 기준 벽시계 + 단조 경과(RunClock). 값은 HikariPoolMXBean에서 한 번에 하나씩 읽는다(네 값이 한 순간의 것은 아니다). */
data class PoolSample(val atMs: Long, val active: Int, val idle: Int, val awaiting: Int, val total: Int)

/**
 * 풀 표본: Tomcat 밖의 데몬 플랫폼 스레드 하나가 [intervalMs]마다 뜬다 — 요청 스레드가 모두 묶여도 계속 뜬다.
 * 앱이 준비되면(ApplicationReadyEvent) 연결을 하나 빌렸다 돌려 풀을 먼저 띄운 뒤 시작한다.
 */
@Component
class PoolSampler(
    private val dataSource: HikariDataSource,
    private val clock: RunClock,
    @Value("\${pool-lab.sample-interval-ms}") val intervalMs: Long,
) {
    private val samples = ConcurrentLinkedQueue<PoolSample>()
    private val count = AtomicInteger()
    private val overflow = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "pool-sampler").apply { isDaemon = true } }

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        require(intervalMs > 0) { "pool-lab.sample-interval-ms는 1 이상" }
        dataSource.connection.close()
        executor.scheduleAtFixedRate(::sample, 0, intervalMs, TimeUnit.MILLISECONDS)
    }

    // 표본 하나를 뜨는 것과 비우기(기준을 다시 잡기)는 서로를 기다린다 — 옛 기준의 표본이 비운 뒤에 들어가지 않게.
    @Synchronized
    private fun sample() {
        val pool = dataSource.hikariPoolMXBean ?: return
        if (count.get() >= MAX_SAMPLES) { overflow.set(true); return }
        samples.add(PoolSample(clock.nowUs() / 1_000, pool.activeConnections, pool.idleConnections, pool.threadsAwaitingConnection, pool.totalConnections))
        count.incrementAndGet()
    }

    fun snapshot(): Map<String, Any> = linkedMapOf("intervalMs" to intervalMs, "overflow" to overflow.get(), "samples" to samples.toList())

    /** 표본을 비우고 실행의 시계 기준을 다시 잡는다(DELETE /records — 실행의 시작). */
    @Synchronized
    fun reset() {
        clock.reset()
        samples.clear(); count.set(0); overflow.set(false)
    }

    private companion object {
        const val MAX_SAMPLES = 100_000 // 50ms 간격이면 83분
    }
}

@RestController
class MeasurementController(private val timings: RequestTimings, private val sampler: PoolSampler, private val db: DbCall) {
    /** 마지막 DELETE /records 뒤의 요청별 시각 기록(JSON 배열, 기록된 차례). */
    @GetMapping("/timings")
    fun timings() = timings.snapshot()

    /** 마지막 DELETE /records 뒤의 풀 표본. */
    @GetMapping("/samples")
    fun samples() = sampler.snapshot()

    /** 시각 기록과 풀 표본을 비우고 시계의 기준을 다시 잡는다. 그때 처리 중이던 요청의 기록은 비운 뒤에 남고 옛 기준을 쓴다. */
    @DeleteMapping("/records")
    fun reset(): ResponseEntity<Void> {
        timings.reset()
        sampler.reset()
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/inflight")
    fun inflight() = mapOf("inflight" to db.inflight())
}
