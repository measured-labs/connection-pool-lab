package lab.pool.analyzer

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 기준 기록(Fixtures.baseline)이 입력 오류 없이 종료 0을 내고, 4절의 모든 지표를 손 계산과 같게 내는지.
// 다른 테스트는 이 기록에서 칸 하나를 바꾼다 — 그래서 이 테스트가 먼저 통과해야 다른 테스트의 실패·통과가 뜻을 갖는다.
class BaselineTest {

    companion object {
        /*
         * 손 계산(docs/measurement.md 4절). 시각은 B_US로부터의 μs, ms = μs/1000.
         * waitMs: f1 (10_100−5_000)=5.1 · f2 (300_550−100_000)=200.55 · f3 0.2 · f4 0.05
         *         s1 0 · s2 (10_500−10_200)=0.3 · s3 (300_600−10_400)=290.2
         * queryMs: f1 0.9 · f2 0.45 · f3 0.8 · f4 0.45 · s1 290 · s2 389.5 · s3 299.4
         * 가까운 순위 x[ceil(p×n)−1]: n=4 → p50 x[1], p95·p99 x[3]; n=3 → p50 x[1], p95·p99 x[2].
         *   fast.elapsedMs 정렬 [2.0, 3, 7.5, 202.25] · fast.waitMs [0.05, 0.2, 5.1, 200.55] 합 205.9
         *   fast.queryMs [0.45, 0.45, 0.8, 0.9] 합 2.6 · slow.elapsedMs [292, 392, 591.5]
         *   slow.waitMs [0, 0.3, 290.2] 합 290.5 · slow.queryMs [290, 299.4, 389.5] 합 978.9
         * 풀 표본 atMs(T+) 0,100,350,500,800 · awaiting 0,2,0,1,0 → (100→350) 250 + (500→800) 300 = 0.55초.
         *   이웃 차 100, 250, 150, 300 → pool.sampleGapMaxMs 300.
         * DB 표본 at_ms(T+) 0, 300, 800 → 이웃 차 300, 500 → db.sampleGapMaxMs 500. active 최대 2, total 최대 3.
         * slow.sentSpreadMs = 정답 sentAtMs(T+) 9, 10, 12 → 12 − 9 = 3(빠른 조회의 T+4·T+699는 넣지 않는다).
         * slow.acquireStartSpreadMs = acquireStartUs 10_000, 10_200, 10_400 → 0.4(startUs는 모두 10_000).
         * 느린 구간 S = 10_000, E = 600_200. held(t): s1 [10_000,300_000) s2 [10_500,400_000) s3 [300_600,600_000).
         *   f1 t=5_000 < S → outside · f2 t=100_000 held 2 ≥ 풀 2 → saturated · f3 t=450_000 held 1 → partial
         *   f4 t=700_000 > E → outside.
         *   saturated waitShare = 200.55 / 202.25 = 0.99159… → 0.992 · outside waitMs [0.05, 5.1] → p50 x[0], p99 x[1].
         * 짝: W = [s3](290.2 ≥ 100), R = [s1(300_000), s2(400_000), s3(600_000)] → (s3, s1).
         *   gap |300_600 − 300_000| = 0.6 · durationDiff |290.2 − 290| = 0.2.
         */
        val EXPECTED_TSV = listOf(
            "answers.fast.count" to "4",
            "answers.fast.errors" to "0",
            "answers.fast.noResponse" to "0",
            "answers.slow.count" to "3",
            "answers.slow.errors" to "0",
            "answers.slow.noResponse" to "0",
            "db.activeMax" to "2",
            "db.sampleGapMaxMs" to "500",
            "db.totalMax" to "3",
            "fast.elapsedMs.max" to "202.25",
            "fast.elapsedMs.p50" to "3",
            "fast.elapsedMs.p95" to "202.25",
            "fast.elapsedMs.p99" to "202.25",
            "fast.outside.count" to "2",
            "fast.outside.waitMs.max" to "5.1",
            "fast.outside.waitMs.p50" to "0.05",
            "fast.outside.waitMs.p99" to "5.1",
            "fast.partial.count" to "1",
            "fast.queryMs.max" to "0.9",
            "fast.queryMs.p50" to "0.45",
            "fast.queryMs.p95" to "0.9",
            "fast.queryMs.p99" to "0.9",
            "fast.queryMs.sum" to "2.6",
            "fast.saturated.count" to "1",
            "fast.saturated.waitMs.max" to "200.55",
            "fast.saturated.waitMs.p50" to "200.55",
            "fast.saturated.waitShare" to "0.992",
            "fast.waitMs.max" to "200.55",
            "fast.waitMs.p50" to "0.2",
            "fast.waitMs.p95" to "200.55",
            "fast.waitMs.p99" to "200.55",
            "fast.waitMs.sum" to "205.9",
            "match.answersWithoutRecord" to "0",
            "match.endpointMismatch" to "0",
            "match.recordsWithoutAnswer" to "0",
            "pool.activeMax" to "2",
            "pool.awaitingMax" to "2",
            "pool.awaitingSeconds" to "0.55",
            "pool.idleMin" to "0",
            "pool.maximumPoolSize" to "2",
            "pool.sampleCount" to "5",
            "pool.sampleGapMaxMs" to "300",
            "pool.sampleIntervalMs" to "50",
            "pool.totalMax" to "2",
            "server.fast.count" to "4",
            "server.fast.result.acquire-error" to "0",
            "server.fast.result.acquire-timeout" to "0",
            "server.fast.result.ok" to "4",
            "server.fast.result.query-error" to "0",
            "server.slow.count" to "3",
            "server.slow.result.acquire-error" to "0",
            "server.slow.result.acquire-timeout" to "0",
            "server.slow.result.ok" to "3",
            "server.slow.result.query-error" to "0",
            "slow.acquireStartSpreadMs" to "0.4",
            "slow.elapsedMs.max" to "591.5",
            "slow.elapsedMs.p50" to "392",
            "slow.elapsedMs.p95" to "591.5",
            "slow.elapsedMs.p99" to "591.5",
            "slow.queryMs.max" to "389.5",
            "slow.queryMs.p50" to "299.4",
            "slow.queryMs.p95" to "389.5",
            "slow.queryMs.p99" to "389.5",
            "slow.queryMs.sum" to "978.9",
            "slow.sentSpreadMs" to "3",
            "slow.waitMatchMaxDurationDiffMs" to "0.2",
            "slow.waitMatchMaxGapMs" to "0.6",
            "slow.waitMs.max" to "290.2",
            "slow.waitMs.p50" to "0.3",
            "slow.waitMs.p95" to "290.2",
            "slow.waitMs.p99" to "290.2",
            "slow.waitMs.sum" to "290.5",
            "slow.waitedOver100msCount" to "1",
        )

        const val BASE_MATCH_LINE = "slowWaitMatch\ts3\twait=290.2ms\treleasedBy=s1\tquery=290ms\tgap=0.6ms\tdurationDiff=0.2ms"
    }

    @Test
    fun `기대 목록 자체가 73개 지표를 UTF-16 사전순으로 든다`() {
        // 테스트 자료의 자기 점검 — 이름은 4절 표에서 옮겼다(구현에서 베끼지 않았다).
        val names = EXPECTED_TSV.map { it.first }
        assertEquals(73, names.toSet().size)
        assertEquals(names.sorted(), names)
    }

    @Test
    fun `유효한 기준 기록은 입력 오류 없이 종료 0을 낸다`() {
        val r = baseline().run()
        r.assertExit(0)
    }

    @Test
    fun `기준 기록의 metrics_tsv는 모든 지표를 이름 순으로 손 계산 값과 같게 낸다`() {
        val r = baseline().run()
        r.assertExit(0)
        val expected = EXPECTED_TSV.joinToString("") { (k, v) -> "$k\t$v\n" }
        assertEquals(expected, r.tsvText) // 있던 낡은 metrics.tsv를 덮어쓴 것도 이것으로 본다
    }

    @Test
    fun `기준 기록의 report_json은 판정 pass와 반올림한 지표와 짝을 낸다`() {
        val r = baseline().run()
        r.assertExit(0)
        val rep = r.report
        assertEquals("pass", rep["verdict"].asString())
        assertTrue(rep["expect"].isNull, "기대 파일이 없으면 expect는 null")
        assertEquals(0, rep["differences"].size())
        val metrics = rep["metrics"]
        assertEquals(EXPECTED_TSV.map { it.first }.toSet(), metrics.propertyNames().toSet())
        for ((k, v) in EXPECTED_TSV) {
            val node = metrics[k]
            assertTrue(node.isNumber, "report.metrics.${k}가 수가 아니다: $node")
            assertEquals(0, BigDecimal(v).compareTo(node.decimalValue()), "report.metrics.$k: $node ≠ $v")
        }
        val matches = rep["slowWaitMatches"]
        assertEquals(1, matches.size())
        val m = matches[0]
        assertEquals("s3", m["requestId"].asString())
        assertEquals("s1", m["releasedByRequestId"].asString())
        assertEquals(0, BigDecimal("290.2").compareTo(m["waitMs"].decimalValue()))
        assertEquals(0, BigDecimal("290").compareTo(m["releasedByQueryMs"].decimalValue()))
        assertEquals(0, BigDecimal("0.6").compareTo(m["gapMs"].decimalValue()))
        assertEquals(0, BigDecimal("0.2").compareTo(m["durationDiffMs"].decimalValue()))
    }

    @Test
    fun `기준 기록의 표준 출력은 지표 줄, 짝 줄, 일치 판정 줄의 차례다`() {
        val r = baseline().run()
        r.assertExit(0)
        val lines = r.stdout.lines().filter { it.isNotEmpty() }
        val metricLines = EXPECTED_TSV.map { (k, v) -> "$k\t$v" }
        // 1. 지표 줄(지표 줄끼리의 차례는 정하지 않는다) → 2. 짝 줄 → 3. 판정 줄
        assertEquals(metricLines.toSet(), lines.take(metricLines.size).toSet(), "앞의 ${metricLines.size}줄은 지표 줄")
        assertEquals(
            listOf(BASE_MATCH_LINE, "판정: 일치 (기대 파일 없음 — 늘 0인 지표만 견줌)"),
            lines.drop(metricLines.size),
        )
    }
}
