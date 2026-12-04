package lab.pool.analyzer

import kotlin.math.abs
import kotlin.math.ceil

// 지표의 식. 정의(경계 포함)는 docs/measurement.md 4절 — 이 파일과 문서가 다르면 문서가 계약이다.

/** 느린 조회가 "연결을 기다렸다"고 보는 문턱(ms). 연결 대기와 쿼리 시간을 가르는 보정의 판정에 쓴다. */
const val WAITED_THRESHOLD_MS = 100.0

/** 가까운 순위 분위수: 오름차순 x[ceil(p·n) − 1]. 빈 목록이면 null. */
fun percentile(values: List<Double>, p: Double): Double? {
    if (values.isEmpty()) return null
    val sorted = values.sorted()
    val rank = ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
    return sorted[rank - 1]
}

/** 이름 앞 [prefix]에 p50·p95·p99·max(빈 목록이면 모두 null), [withSum]이면 sum(빈 목록이면 null). */
private fun MutableMap<String, Double?>.distribution(prefix: String, values: List<Double>, withSum: Boolean) {
    put("$prefix.p50", percentile(values, 0.50))
    put("$prefix.p95", percentile(values, 0.95))
    put("$prefix.p99", percentile(values, 0.99))
    put("$prefix.max", values.maxOrNull())
    if (withSum) put("$prefix.sum", if (values.isEmpty()) null else values.sum())
}

/**
 * 연결을 기다린 느린 조회 하나와, 그 연결을 내준 것으로 맞춘 느린 조회. [gapMs] = 두 **시각**(받은 때, 내준 쿼리가 끝난 때)의 차,
 * [durationDiffMs] = 두 **시간**(기다린 시간, 내준 쿼리의 시간)의 차.
 */
data class SlowWaitMatch(
    val requestId: String,
    val waitMs: Double,
    val releasedByRequestId: String,
    val releasedByQueryMs: Double,
    val gapMs: Double,
    val durationDiffMs: Double,
)

/** 이웃한 두 시각의 차 가운데 가장 큰 것. 시각이 둘보다 적으면 null. */
private fun maxGap(times: List<Long>): Double? = times.zipWithNext { a, b -> (b - a).toDouble() }.maxOrNull()

class Report(val metrics: Map<String, Double?>, val slowWaitMatches: List<SlowWaitMatch>)

fun computeMetrics(run: RunInputs): Report {
    val m = linkedMapOf<String, Double?>()
    val answersById = run.answers.associateBy { it.requestId }
    val timingsById = run.timings.associateBy { it.requestId }

    // 1. 건수와 대조
    for (e in ENDPOINTS) {
        val answers = run.answers.filter { it.endpoint == e }
        val timings = run.timings.filter { it.endpoint == e }
        m["answers.$e.count"] = answers.size.toDouble()
        m["answers.$e.errors"] = answers.count { it.status != 200 }.toDouble()
        m["answers.$e.noResponse"] = answers.count { it.status == 0 }.toDouble()
        m["server.$e.count"] = timings.size.toDouble()
        for (r in RESULTS) m["server.$e.result.$r"] = timings.count { it.result == r }.toDouble()
    }
    m["match.answersWithoutRecord"] = run.answers.count { it.requestId !in timingsById }.toDouble()
    m["match.recordsWithoutAnswer"] = run.timings.count { it.requestId !in answersById }.toDouble()
    m["match.endpointMismatch"] = run.answers.count { a -> timingsById[a.requestId]?.let { it.endpoint != a.endpoint } == true }.toDouble()

    // 2. 끝점별 응답 시간(k6), 연결 대기, 쿼리 시간
    for (e in ENDPOINTS) {
        m.distribution("$e.elapsedMs", run.answers.filter { it.endpoint == e }.map { it.elapsedMs }, withSum = false)
        val timings = run.timings.filter { it.endpoint == e }
        m.distribution("$e.waitMs", timings.map { it.waitMs }, withSum = true)
        m.distribution("$e.queryMs", timings.mapNotNull { it.queryMs }, withSum = true)
    }

    // 3. 풀 표본과 DB 표본
    m["pool.maximumPoolSize"] = run.maximumPoolSize.toDouble()
    m["pool.sampleIntervalMs"] = run.sampleIntervalMs.toDouble()
    m["pool.sampleCount"] = run.samples.size.toDouble()
    m["pool.activeMax"] = run.samples.maxOf { it.active }.toDouble()
    m["pool.awaitingMax"] = run.samples.maxOf { it.awaiting }.toDouble()
    m["pool.totalMax"] = run.samples.maxOf { it.total }.toDouble()
    m["pool.idleMin"] = run.samples.minOf { it.idle }.toDouble()
    m["pool.awaitingSeconds"] = run.samples.zipWithNext().filter { (a, _) -> a.awaiting > 0 }.sumOf { (a, b) -> (b.atMs - a.atMs).toDouble() } / 1000.0
    m["pool.sampleGapMaxMs"] = maxGap(run.samples.map { it.atMs })
    m["db.activeMax"] = run.dbSamples.maxOf { it.active }.toDouble()
    m["db.totalMax"] = run.dbSamples.maxOf { it.total }.toDouble()
    m["db.sampleGapMaxMs"] = maxGap(run.dbSamples.map { it.atMs })

    // 4. 느린 조회: 함께 나갔는지(보낸 때·연결을 달라고 한 때의 퍼짐), 연결을 기다린 것과 그 대기가 앞선 느린 쿼리와 맞는지
    val slowOk = run.timings.filter { it.endpoint == "slow" && it.result == "ok" }
    val slowAll = run.timings.filter { it.endpoint == "slow" }
    val slowSent = run.answers.filter { it.endpoint == "slow" }.map { it.sentAtMs }
    m["slow.sentSpreadMs"] = if (slowSent.isEmpty()) null else (slowSent.max() - slowSent.min()).toDouble()
    m["slow.acquireStartSpreadMs"] = if (slowAll.isEmpty()) null else (slowAll.maxOf { it.acquireStartUs } - slowAll.minOf { it.acquireStartUs }) / 1000.0
    m["slow.waitedOver100msCount"] = slowAll.count { it.waitMs >= WAITED_THRESHOLD_MS }.toDouble()
    val waited = slowOk.filter { it.waitMs >= WAITED_THRESHOLD_MS }.sortedWith(compareBy({ it.acquireEndUs }, { it.requestId }))
    val releases = slowOk.sortedWith(compareBy({ it.queryEndUs!! }, { it.requestId }))
    val matches = waited.mapIndexed { i, w ->
        val r = releases[i] // i < waited.size ≤ releases.size
        SlowWaitMatch(
            w.requestId, w.waitMs, r.requestId, r.queryMs!!,
            gapMs = abs(w.acquireEndUs - r.queryEndUs!!) / 1000.0,
            durationDiffMs = abs((w.acquireEndUs - w.acquireStartUs) - (r.queryEndUs - r.queryStartUs!!)) / 1000.0,
        )
    }
    m["slow.waitMatchMaxGapMs"] = matches.maxOfOrNull { it.gapMs }
    m["slow.waitMatchMaxDurationDiffMs"] = matches.maxOfOrNull { it.durationDiffMs }

    // 5. 빠른 조회를 연결을 달라고 한 때로 가른다: 느린 조회가 풀을 다 쥔 때(saturated), 느린 구간 밖(outside), 그 사이(partial)
    val spanStart = slowAll.minOfOrNull { it.acquireStartUs }
    val spanEnd = slowAll.maxOfOrNull { it.endUs }
    fun heldBySlow(t: Long) = slowOk.count { it.acquireEndUs <= t && t < it.queryEndUs!! }
    val buckets = run.timings.filter { it.endpoint == "fast" }.groupBy { f ->
        val t = f.acquireStartUs
        when {
            spanStart == null || spanEnd == null || t < spanStart || t > spanEnd -> "outside"
            heldBySlow(t) >= run.maximumPoolSize -> "saturated"
            else -> "partial"
        }
    }
    for (b in listOf("saturated", "partial", "outside")) m["fast.$b.count"] = (buckets[b]?.size ?: 0).toDouble()
    val saturated = buckets["saturated"].orEmpty()
    m["fast.saturated.waitMs.p50"] = percentile(saturated.map { it.waitMs }, 0.50)
    m["fast.saturated.waitMs.max"] = saturated.maxOfOrNull { it.waitMs }
    val withAnswer = saturated.mapNotNull { t -> answersById[t.requestId]?.let { t to it } }
    val elapsedSum = withAnswer.sumOf { it.second.elapsedMs }
    m["fast.saturated.waitShare"] = if (withAnswer.isEmpty() || elapsedSum <= 0.0) null else withAnswer.sumOf { it.first.waitMs } / elapsedSum
    val outside = buckets["outside"].orEmpty().map { it.waitMs }
    m["fast.outside.waitMs.p50"] = percentile(outside, 0.50)
    m["fast.outside.waitMs.p99"] = percentile(outside, 0.99)
    m["fast.outside.waitMs.max"] = outside.maxOrNull()

    return Report(m, matches)
}

/** 늘 0이어야 하는 지표(기대 파일이 없어도 견준다). */
val ALWAYS_ZERO = listOf("match.answersWithoutRecord", "match.recordsWithoutAnswer", "match.endpointMismatch")
