package lab.pool.analyzer

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// docs/measurement.md 4절의 지표마다: 손으로 계산한 값, 그리고 경계의 받는 쪽·거절하는 쪽 짝.
// 기준 기록(BaselineTest)에서 칸 하나를 바꾸는 것을 기본으로 하고, 값의 모임이 필요한 분위수·짝 맞추기는 작은 기록을 따로 만든다.
// 지표 테스트도 종료 코드를 본다 — 입력 오류로 엉뚱하게 지나가지 않게.
class MetricsTest {

    private fun ok(f: Fixture): RunResult = f.run().also { it.assertExit(0) }

    // ---------- 4-1 건수 ----------

    @Test
    fun `errors는 status가 200이 아닌 모든 줄이다 - 201도 든다`() {
        ok(baseline().setAnswer("f3", "status", "201"))
            .assertMetrics("answers.fast.errors" to "1", "answers.fast.noResponse" to "0", "answers.slow.errors" to "0")
    }

    @Test
    fun `noResponse는 status 0이고 errors에도 든다`() {
        ok(baseline().setAnswer("s2", "status", "0"))
            .assertMetrics("answers.slow.errors" to "1", "answers.slow.noResponse" to "1", "answers.fast.errors" to "0")
    }

    @Test
    fun `결과별 수는 넷 모두 내고 query-error는 쿼리 시간에 든다`() {
        val r = ok(baseline().setTiming("f3", "result", q("query-error")))
        r.assertMetrics(
            "server.fast.count" to "4", "server.fast.result.ok" to "3", "server.fast.result.query-error" to "1",
            "server.fast.result.acquire-timeout" to "0", "server.fast.result.acquire-error" to "0",
            "fast.queryMs.sum" to "2.6",
        )
    }

    @Test
    fun `acquire-timeout은 연결 대기에 들고 쿼리 시간에는 들지 않는다`() {
        // f4: query 칸 없음 → fast.queryMs = [0.9, 0.45, 0.8] → 정렬 [0.45, 0.8, 0.9], p50 x[1]=0.8, 합 2.15.
        // fast.waitMs는 그대로(넷, 합 205.9).
        val r = ok(baseline().setTiming("f4", "result", q("acquire-timeout"))
            .setTiming("f4", "queryStartUs", "null").setTiming("f4", "queryEndUs", "null"))
        r.assertMetrics(
            "server.fast.result.acquire-timeout" to "1", "server.fast.result.ok" to "3",
            "fast.queryMs.p50" to "0.8", "fast.queryMs.sum" to "2.15", "fast.queryMs.max" to "0.9",
            "fast.waitMs.sum" to "205.9",
        )
    }

    @Test
    fun `acquire-error는 자기 칸에 센다`() {
        val r = ok(baseline().setTiming("s2", "result", q("acquire-error"))
            .setTiming("s2", "queryStartUs", "null").setTiming("s2", "queryEndUs", "null"))
        r.assertMetrics("server.slow.result.acquire-error" to "1", "server.slow.result.ok" to "2", "server.slow.count" to "3")
    }

    @Test
    fun `elapsedMs는 오류 응답의 줄도 든다`() {
        // f3(2.0)를 503으로: 빼면 [2.25, 7.5, 202.25]의 p50 = 7.5, 넣으면 [2.0, 2.25, 7.5, 202.25]의 p50 = 2.25.
        ok(baseline().setAnswer("f3", "status", "503")).assertMetric("fast.elapsedMs.p50", "2.25")
    }

    // ---------- 분위수 (가까운 순위) ----------

    @Test
    fun `분위수는 가까운 순위다 - 20개`() {
        // 1..20을 섞어 넣는다. p50 = x[ceil(10)−1] = 10, p95 = x[ceil(19)−1] = 19, p99 = x[ceil(19.8)−1] = 20.
        val order = listOf(13, 2, 20, 7, 1, 19, 4, 16, 10, 11, 5, 18, 3, 9, 14, 6, 17, 12, 8, 15)
        val r = ok(fastOnly(order.map { "$it" }, order.map { it * 1000L }))
        r.assertMetrics(
            "fast.elapsedMs.p50" to "10", "fast.elapsedMs.p95" to "19", "fast.elapsedMs.p99" to "20", "fast.elapsedMs.max" to "20",
            "fast.waitMs.p50" to "10", "fast.waitMs.p95" to "19", "fast.waitMs.p99" to "20", "fast.waitMs.max" to "20",
            "fast.waitMs.sum" to "210",
            "fast.outside.waitMs.p50" to "10", "fast.outside.waitMs.p99" to "20", "fast.outside.waitMs.max" to "20",
        )
    }

    @Test
    fun `분위수는 가까운 순위다 - 100개에서 p99는 99번째 값`() {
        // p99 = x[ceil(99)−1] = x[98] = 99, p95 = 95, p50 = 50.
        val vals = (1..100).reversed()
        val r = ok(fastOnly(vals.map { "$it" }))
        r.assertMetrics("fast.elapsedMs.p50" to "50", "fast.elapsedMs.p95" to "95", "fast.elapsedMs.p99" to "99", "fast.elapsedMs.max" to "100")
    }

    @Test
    fun `분위수는 가까운 순위다 - 3개에서 p50은 가운데`() {
        // 기준 기록의 slow.elapsedMs = [292, 392, 591.5] → p50 x[ceil(1.5)−1] = x[1]. 가운데를 바꾸면 따라 바뀐다.
        ok(baseline().setAnswer("s2", "elapsedMs", "300")).assertMetric("slow.elapsedMs.p50", "300")
    }

    @Test
    fun `값이 하나면 분위수와 max와 sum이 모두 그 값`() {
        val r = ok(fastOnly(listOf("7"), listOf(3_000)))
        r.assertMetrics(
            "fast.elapsedMs.p50" to "7", "fast.elapsedMs.p95" to "7", "fast.elapsedMs.p99" to "7", "fast.elapsedMs.max" to "7",
            "fast.waitMs.p50" to "3", "fast.waitMs.sum" to "3", "fast.queryMs.sum" to "0.5",
        )
    }

    @Test
    fun `값이 없으면 분위수와 max와 sum이 null이다 - 느린 조회 없음`() {
        val r = ok(fastOnly(listOf("1", "2", "3")))
        val nulls = listOf("slow.elapsedMs.", "slow.waitMs.", "slow.queryMs.").flatMap { p ->
            listOf("p50", "p95", "p99", "max").map { p + it }
        } + listOf("slow.waitMs.sum", "slow.queryMs.sum", "slow.waitMatchMaxGapMs",
            "fast.saturated.waitMs.p50", "fast.saturated.waitMs.max", "fast.saturated.waitShare")
        r.assertMetrics(*nulls.map { it to "null" }.toTypedArray())
        r.assertMetrics(
            "answers.slow.count" to "0", "server.slow.count" to "0", "server.slow.result.ok" to "0",
            "slow.waitedOver100msCount" to "0",
            "fast.saturated.count" to "0", "fast.partial.count" to "0", "fast.outside.count" to "3",
        )
        // report.json에서도 null
        assertTrue(r.report["metrics"]["slow.waitMs.sum"].isNull)
        assertEquals(0, r.report["slowWaitMatches"].size())
    }

    @Test
    fun `쿼리 칸이 있는 기록이 없으면 queryMs의 sum도 null이다(0이 아니다)`() {
        val r = ok(fastOnly(listOf("5", "6"), results = listOf("acquire-timeout", "acquire-timeout")))
        r.assertMetrics(
            "fast.queryMs.p50" to "null", "fast.queryMs.max" to "null", "fast.queryMs.sum" to "null",
            "fast.waitMs.sum" to "0.2",
        )
    }

    // ---------- 4-3 풀 표본 ----------

    @Test
    fun `awaitingSeconds는 awaiting이 0보다 큰 표본에서 다음 표본까지의 간격을 더한다`() {
        // 표본 2(T+350, awaiting 0)를 1로: +150ms → 0.7초.
        ok(baseline().setSample(2, "awaiting", "1")).assertMetric("pool.awaitingSeconds", "0.7")
    }

    @Test
    fun `awaitingSeconds는 마지막 표본을 더하지 않는다`() {
        ok(baseline().setSample(4, "awaiting", "3")).assertMetrics("pool.awaitingSeconds" to "0.55", "pool.awaitingMax" to "3")
    }

    @Test
    fun `awaitingSeconds는 표본이 하나면 0`() {
        // 정답 하나(보낸 때 T, 걸린 시간 0) — 표본 하나(T)가 부하를 덮는다.
        val f = fastOnly(listOf("0")).let {
            it.copy(
                answers = listOf(answer("f0", "fast", T_MS, "0")),
                samples = listOf(sample(T_MS, 1, 0, 4, 1)),
            )
        }
        ok(f).assertMetrics("pool.awaitingSeconds" to "0", "pool.sampleCount" to "1", "pool.awaitingMax" to "4")
    }

    @Test
    fun `풀 표본의 최댓값과 idle 최솟값은 모든 표본에서`() {
        val r = ok(baseline().setSample(3, "active", "7").setSample(4, "total", "9").setSample(0, "idle", "5"))
        r.assertMetrics("pool.activeMax" to "7", "pool.totalMax" to "9", "pool.idleMin" to "0")
    }

    @Test
    fun `idleMin은 모든 표본의 최솟값이다`() {
        // 0인 두 표본을 3으로 → idle = [2, 3, 3, 1, 2] → 1.
        ok(baseline().setSample(1, "idle", "3").setSample(2, "idle", "3")).assertMetric("pool.idleMin", "1")
    }

    @Test
    fun `DB 표본의 최댓값은 active와 total에서 따로`() {
        val f = baseline().copy(dbLines = listOf(DB_HEADER, "$T_MS,5,0,9,6", "${T_MS + 1},1,0,0,8"))
        ok(f).assertMetrics("db.activeMax" to "5", "db.totalMax" to "8")
    }

    // ---------- 4-4 문턱 100ms와 짝 맞추기 ----------

    private fun threshold(waitUs: Long) = slowOnly(
        SlowRow("a", 0, 0, 300_000),
        SlowRow("b", 0, waitUs, waitUs + 200_000),
    )

    @Test
    fun `문턱 100ms - 바로 아래 99_999는 세지 않고 짝도 없다`() {
        val r = ok(threshold(99_999))
        r.assertMetrics("slow.waitedOver100msCount" to "0", "slow.waitMatchMaxGapMs" to "null")
        assertEquals(0, r.report["slowWaitMatches"].size())
    }

    @Test
    fun `문턱 100ms - 같음 100_000은 세고 짝을 맞춘다`() {
        // W = [b], R = [a(300_000), b(300_000)] → (b, a), gap |100_000 − 300_000| = 200.
        val r = ok(threshold(100_000))
        r.assertMetrics("slow.waitedOver100msCount" to "1", "slow.waitMatchMaxGapMs" to "200")
        assertEquals("b", r.report["slowWaitMatches"][0]["requestId"].asString())
    }

    @Test
    fun `문턱 100ms - 바로 위 100_001은 센다`() {
        ok(threshold(100_001)).assertMetric("slow.waitedOver100msCount", "1")
    }

    @Test
    fun `waitedOver100msCount는 느린 조회만 센다`() {
        // 기준 기록의 f2(빠른 조회)는 200.55ms를 기다렸지만 세지 않는다 — s3 하나.
        ok(baseline()).assertMetric("slow.waitedOver100msCount", "1")
    }

    @Test
    fun `waitedOver100msCount는 ok가 아닌 느린 조회도 세지만 짝에는 넣지 않는다`() {
        val r = ok(slowOnly(SlowRow("a", 0, 0, 300_000), SlowRow("t", 0, 150_000, 0, result = "acquire-timeout")))
        r.assertMetrics("slow.waitedOver100msCount" to "1", "slow.waitMatchMaxGapMs" to "null")
        assertEquals(0, r.report["slowWaitMatches"].size())
    }

    @Test
    fun `짝은 W와 R을 차례대로 맞추고 waitMatchMaxGapMs는 그 최댓값이다`() {
        // a: 0..300_000, b: 대기 301ms, 쿼리 끝 600_000, c: 대기 602.5ms, 쿼리 끝 900_000.
        // W = [b(301_000), c(602_500)], R = [a(300_000), b(600_000), c(900_000)].
        // (b, a) gap 1.0, (c, b) gap 2.5 → 최댓값 2.5.
        val r = ok(slowOnly(
            SlowRow("c", 0, 602_500, 900_000),
            SlowRow("a", 0, 0, 300_000),
            SlowRow("b", 0, 301_000, 600_000),
        ))
        r.assertMetrics("slow.waitedOver100msCount" to "2", "slow.waitMatchMaxGapMs" to "2.5")
        val ms = r.report["slowWaitMatches"]
        assertEquals(2, ms.size())
        assertEquals(listOf("b", "c"), ms.items().map { it["requestId"].asString() })
        assertEquals(listOf("a", "b"), ms.items().map { it["releasedByRequestId"].asString() })
        assertNum("301", ms[0]["waitMs"]); assertNum("602.5", ms[1]["waitMs"])
        assertNum("300", ms[0]["releasedByQueryMs"]); assertNum("299", ms[1]["releasedByQueryMs"])
        assertNum("1", ms[0]["gapMs"]); assertNum("2.5", ms[1]["gapMs"])
        assertEquals(2, r.stdout.lines().count { it.startsWith("slowWaitMatch\t") })
    }

    @Test
    fun `gapMs는 절댓값이다 - 연결을 받은 때가 돌려준 때보다 이르다`() {
        // s3의 acquireEndUs를 299_000으로(여전히 289ms 대기): gap |299_000 − 300_000| = 1.
        val r = ok(baseline().setTimingUs("s3", "acquireEndUs", 299_000))
        r.assertMetric("slow.waitMatchMaxGapMs", "1")
        assertNum("1", r.report["slowWaitMatches"][0]["gapMs"])
    }

    @Test
    fun `짝의 정렬 - acquireEndUs와 queryEndUs가 같으면 requestId 순으로 가른다`() {
        // 파일 차례: w-b, w-a, r-b, r-a. r-a는 쿼리 1000ms, r-b는 500ms(같은 때 끝남).
        // W(acquireEndUs 동점) = [w-a, w-b], R = [r-a, r-b, w-a, w-b] → (w-a, r-a), (w-b, r-b).
        val r = ok(slowOnly(
            SlowRow("w-b", 0, 1_000_000, 2_000_000),
            SlowRow("w-a", 0, 1_000_000, 2_000_000),
            SlowRow("r-b", 0, 0, 1_000_000, qS = 500_000),
            SlowRow("r-a", 0, 0, 1_000_000),
        ))
        val ms = r.report["slowWaitMatches"]
        assertEquals(listOf("w-a", "w-b"), ms.items().map { it["requestId"].asString() })
        assertEquals(listOf("r-a", "r-b"), ms.items().map { it["releasedByRequestId"].asString() })
        assertNum("1000", ms[0]["releasedByQueryMs"]); assertNum("500", ms[1]["releasedByQueryMs"])
    }

    @Test
    fun `R은 ok인 느린 조회만 든다`() {
        // s1을 query-error로: R = [s2(400_000), s3(600_000)] → (s3, s2), gap |300_600 − 400_000| = 99.4.
        val r = ok(baseline().setTiming("s1", "result", q("query-error")))
        r.assertMetric("slow.waitMatchMaxGapMs", "99.4")
        assertEquals("s2", r.report["slowWaitMatches"][0]["releasedByRequestId"].asString())
    }

    // ---------- 4-5 느린 구간으로 가르기 ----------

    private fun RunResult.classes(sat: Int, partial: Int, outside: Int) = assertMetrics(
        "fast.saturated.count" to "$sat", "fast.partial.count" to "$partial", "fast.outside.count" to "$outside",
    )

    @Test fun `구간의 앞 끝 - t = S는 구간 안`() = ok(baseline().setTimingUs("f1", "acquireStartUs", 10_000)).classes(1, 2, 1)
    @Test fun `구간의 앞 끝 - t = S−1은 outside`() = ok(baseline().setTimingUs("f1", "acquireStartUs", 9_999)).classes(1, 1, 2)
    @Test fun `구간의 뒤 끝 - t = E는 구간 안`() = ok(baseline().setTimingUs("f4", "acquireStartUs", 600_200)).classes(1, 2, 1)
    @Test fun `구간의 뒤 끝 - t = E+1은 outside`() = ok(baseline().setTimingUs("f4", "acquireStartUs", 600_201)).classes(1, 1, 2)

    @Test
    fun `구간의 끝 E는 queryEndUs가 아니라 endUs의 최대다`() =
        ok(baseline().setTimingUs("f4", "acquireStartUs", 600_100)).classes(1, 2, 1)

    @Test
    fun `구간의 앞 S는 startUs가 아니라 acquireStartUs의 최소다`() =
        ok(baseline().setTimingUs("s1", "startUs", 1_000)).classes(1, 1, 2)

    @Test
    fun `구간은 ok가 아닌 느린 조회의 시각도 쓴다`() {
        // s1을 acquire-timeout으로 바꾸되 acquireStartUs를 4_000으로 당긴다 → S = 4_000, f1(5_000)이 구간 안.
        // held(5_000) = 0 → partial.
        val f = baseline().setTiming("s1", "result", q("acquire-timeout"))
            .setTiming("s1", "queryStartUs", "null").setTiming("s1", "queryEndUs", "null")
            .setTimingUs("s1", "startUs", 4_000).setTimingUs("s1", "acquireStartUs", 4_000)
        ok(f).assertMetric("fast.outside.count", "1")
    }

    @Test fun `held - acquireEndUs = t면 쥔 것으로 센다(saturated)`() = ok(baseline().setTimingUs("f3", "acquireStartUs", 10_500)).classes(2, 0, 2)
    @Test fun `held - acquireEndUs = t+1이면 세지 않는다(partial)`() = ok(baseline().setTimingUs("f3", "acquireStartUs", 10_499)).classes(1, 1, 2)
    @Test fun `held - queryEndUs = t면 이미 돌려준 것(partial)`() = ok(baseline().setTimingUs("f3", "acquireStartUs", 300_000)).classes(1, 1, 2)
    @Test fun `held - queryEndUs = t+1이면 아직 쥔 것(saturated)`() = ok(baseline().setTimingUs("f3", "acquireStartUs", 299_999)).classes(2, 0, 2)

    @Test
    fun `saturated는 held가 풀 크기와 같을 때도 든다 - 풀 3이면 partial`() {
        ok(baseline()).classes(1, 1, 2) // 짝: held 2 = 풀 2 → saturated
        ok(baseline().copy(settings = """{"hikari":{"maximumPoolSize":3}}""")).classes(0, 2, 2)
    }

    @Test
    fun `held는 ok인 느린 조회만 센다`() =
        ok(baseline().setTiming("s2", "result", q("query-error"))).classes(0, 2, 2)

    @Test
    fun `saturated 칸의 연결 대기와 waitShare - 둘일 때`() {
        // f3을 saturated로(t=10_500): wait (450_200 − 10_500)/1000 = 439.7.
        // saturated waitMs = [200.55, 439.7] → p50 x[0] = 200.55, max 439.7.
        // waitShare = (200.55 + 439.7) / (202.25 + 2.0) = 640.25 / 204.25 = 3.1346… → 3.135(1을 넘어도 자르지 않는다).
        // outside = f1(5.1), f4(0.05) 그대로.
        val r = ok(baseline().setTimingUs("f3", "acquireStartUs", 10_500))
        r.assertMetrics(
            "fast.saturated.waitMs.p50" to "200.55", "fast.saturated.waitMs.max" to "439.7",
            "fast.saturated.waitShare" to "3.135",
            "fast.outside.waitMs.p50" to "0.05", "fast.outside.waitMs.p99" to "5.1", "fast.outside.waitMs.max" to "5.1",
        )
    }

    @Test
    fun `waitShare는 정답이 있는 saturated 기록만으로 계산한다`() {
        // f3을 saturated로 하고 f3의 정답을 뺀다 → f2만: 200.55 / 202.25 → 0.992. (정답이 빠져 종료 2)
        val r = baseline().setTimingUs("f3", "acquireStartUs", 10_500).withoutAnswer("f3").run()
        r.assertExit(2)
        r.assertMetrics("fast.saturated.waitShare" to "0.992", "fast.saturated.count" to "2", "fast.saturated.waitMs.max" to "439.7")
    }

    @Test
    fun `waitShare는 정답이 있는 saturated 기록이 없으면 null`() {
        val r = baseline().withoutAnswer("f2").run()
        r.assertExit(2)
        r.assertMetrics("fast.saturated.waitShare" to "null", "fast.saturated.count" to "1", "fast.saturated.waitMs.p50" to "200.55")
    }

    @Test
    fun `waitShare는 elapsedMs의 합이 0이면 null`() {
        ok(baseline().setAnswer("f2", "elapsedMs", "0")).assertMetric("fast.saturated.waitShare", "null")
    }

    @Test
    fun `waitShare는 1을 넘어도 자르지 않는다`() {
        // 200.55 / 100.275 = 2.
        ok(baseline().setAnswer("f2", "elapsedMs", "100.275")).assertMetric("fast.saturated.waitShare", "2")
    }

    // ---------- 5절 반올림과 표기 ----------

    @Test
    fun `반올림은 HALF_UP - 2_0625는 2_063`() {
        // f4의 elapsedMs를 2.0625로: fast.elapsedMs 정렬 [2.0, 2.0625, 7.5, 202.25] → p50 = 2.0625.
        // 2.0625는 2진수로 정확히 나타나는 값 — HALF_EVEN·HALF_DOWN·버림이면 2.062.
        val r = ok(baseline().setAnswer("f4", "elapsedMs", "2.0625"))
        r.assertMetric("fast.elapsedMs.p50", "2.063")
        assertNum("2.063", r.report["metrics"]["fast.elapsedMs.p50"])
    }

    @Test
    fun `반올림은 HALF_UP - 2_0624는 2_062`() {
        ok(baseline().setAnswer("f4", "elapsedMs", "2.0624")).assertMetric("fast.elapsedMs.p50", "2.062")
    }

    @Test
    fun `반올림 뒤 끝의 0과 소수점을 지운다 - 391_9996은 392`() {
        // slow.elapsedMs 정렬 [292, 391.9996, 591.5] → p50 = 391.9996 → 392.000 → 392.
        ok(baseline().setAnswer("s2", "elapsedMs", "391.9996")).assertMetric("slow.elapsedMs.p50", "392")
    }

    @Test
    fun `큰 값도 지수 표기 없이 10진으로 낸다`() {
        ok(baseline().copy(settings = """{"hikari":{"maximumPoolSize":10000000}}""")).assertMetric("pool.maximumPoolSize", "10000000")
    }

    @Test
    fun `ms 값은 μs 차를 1000으로 나눈 것이다 - 1μs는 0_001`() {
        // f4의 acquireEndUs를 700_001로: wait 0.001 → fast.waitMs 정렬 [0.001, 0.2, 5.1, 200.55], outside p50 = 0.001.
        ok(baseline().setTimingUs("f4", "acquireEndUs", 700_001)).assertMetric("fast.outside.waitMs.p50", "0.001")
    }

    private fun assertNum(expected: String, node: tools.jackson.databind.JsonNode?) {
        assertTrue(node != null && node.isNumber, "수가 아니다: $node")
        assertEquals(0, BigDecimal(expected).compareTo(node.decimalValue()), "$node ≠ $expected")
    }
}
