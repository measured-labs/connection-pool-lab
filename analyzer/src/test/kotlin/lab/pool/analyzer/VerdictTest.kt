package lab.pool.analyzer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// docs/measurement.md 5절 — 늘 0이어야 하는 지표, 기대 파일과의 비교, 종료 코드 0·1·2, report.json의 판정과 differences.
// 기준 기록(종료 0)에서 칸 하나를 바꾸거나 기대 파일 하나를 더한다.
class VerdictTest {

    private fun RunResult.assertFail(vararg diffs: String) {
        assertExit(2)
        assertEquals("fail", report["verdict"].asString())
        assertEquals(diffs.toList(), differences())
        val lines = stdout.lines()
        assertTrue(lines.any { it.startsWith("판정: 기대와 다름") }, "판정 줄\n$stdout")
        for (d in diffs) assertTrue("  - $d" in lines, "표준 출력에 '  - $d' 줄이 없다\n$stdout")
    }

    private fun RunResult.assertPass() {
        assertExit(0)
        assertEquals("pass", report["verdict"].asString())
        assertEquals(emptyList(), differences())
    }

    // ---------- 늘 0이어야 하는 지표 (기대 파일 없이도) ----------

    @Test
    fun `정답에 있고 서버 기록에 없으면 기대 파일 없이도 다름 종료 2`() {
        val r = baseline().plusAnswer(answer("x1", "fast", T_MS + 500, "1.0")).run()
        r.assertFail("match.answersWithoutRecord: 1 — 늘 0이어야 한다")
        r.assertMetrics("match.answersWithoutRecord" to "1", "match.recordsWithoutAnswer" to "0", "match.endpointMismatch" to "0",
            "answers.fast.count" to "5", "server.fast.count" to "4")
        assertTrue(r.report["expect"].isNull)
    }

    @Test
    fun `서버 기록에 있고 정답에 없으면 다름 종료 2`() {
        val r = baseline().withoutAnswer("f4").run()
        r.assertFail("match.recordsWithoutAnswer: 1 — 늘 0이어야 한다")
        r.assertMetrics("match.answersWithoutRecord" to "0", "match.recordsWithoutAnswer" to "1")
    }

    @Test
    fun `같은 requestId인데 끝점이 다르면 endpointMismatch로 다름 종료 2`() {
        val r = baseline().setAnswer("f1", "endpoint", q("slow")).run()
        r.assertFail("match.endpointMismatch: 1 — 늘 0이어야 한다")
        r.assertMetrics("match.answersWithoutRecord" to "0", "match.recordsWithoutAnswer" to "0", "match.endpointMismatch" to "1",
            "answers.slow.count" to "4", "answers.fast.count" to "3")
    }

    @Test
    fun `다름이어도 보고는 쓰고 있던 것을 덮어쓴다`() {
        val r = baseline().withoutAnswer("f4").run()
        r.assertExit(2)
        assertEquals("3", r.m("answers.fast.count"))
        assertTrue("stale" !in r.tsvText)
    }

    // ---------- 기대 파일 ----------

    @Test
    fun `기대 안이면 pass 종료 0이고 expect는 기대 파일의 파일 이름`() {
        val r = baseline().run(expect = """{"pool.activeMax":{"min":2,"max":2},"slow.waitMs.sum":{"max":1000}}""", expectName = "my-expect.json")
        r.assertPass()
        assertEquals("my-expect.json", r.report["expect"].asString())
        assertTrue("판정: 일치 (기대 파일 my-expect.json)" in r.stdout.lines(), r.stdout)
    }

    @Test fun `min 경계 - 값 = min은 통과`() = baseline().run(expect = """{"pool.activeMax":{"min":2}}""").assertPass()

    @Test
    fun `min 경계 - 값이 min보다 작으면 다름`() =
        baseline().run(expect = """{"pool.activeMax":{"min":2.001}}""").assertFail("pool.activeMax: 2 — 기대 [2.001, null] 밖")

    @Test fun `max 경계 - 값 = max는 통과`() = baseline().run(expect = """{"pool.activeMax":{"max":2}}""").assertPass()

    @Test
    fun `max 경계 - 값이 max보다 크면 다름`() =
        baseline().run(expect = """{"pool.activeMax":{"max":1.999}}""").assertFail("pool.activeMax: 2 — 기대 [null, 1.999] 밖")

    @Test
    fun `반올림하지 않은 값으로 견준다 - 0_99159는 min 0_992 밖`() {
        // fast.saturated.waitShare = 200.55/202.25 = 0.991594…(출력은 0.992).
        // 값은 반올림해 0.992로 적고, 경계는 적힌 그대로 0.992(5절 수의 표기).
        baseline().run(expect = """{"fast.saturated.waitShare":{"min":0.992}}""")
            .assertFail("fast.saturated.waitShare: 0.992 — 기대 [0.992, null] 밖")
    }

    @Test
    fun `반올림하지 않은 값으로 견준다 - 0_99159는 max 0_9916 안, 0_9915 밖`() {
        baseline().run(expect = """{"fast.saturated.waitShare":{"max":0.9916}}""").assertPass()
        // 5절의 예 그대로: 경계 0.9915는 반올림하지 않는다.
        baseline().run(expect = """{"fast.saturated.waitShare":{"max":0.9915}}""")
            .assertFail("fast.saturated.waitShare: 0.992 — 기대 [null, 0.9915] 밖")
    }

    @Test
    fun `값이 null이면 다름 - 값 없음`() {
        // f2의 elapsedMs = 0 → waitShare null(입력은 유효 — MetricsTest).
        baseline().setAnswer("f2", "elapsedMs", "0").run(expect = """{"fast.saturated.waitShare":{"min":0}}""")
            .assertFail("fast.saturated.waitShare: 값 없음 — 기대 [0, null]")
    }

    @Test
    fun `값이 null이 아니면 같은 기대가 통과 - 위의 짝`() =
        baseline().run(expect = """{"fast.saturated.waitShare":{"min":0}}""").assertPass()

    @Test
    fun `differences는 늘 0인 지표를 먼저, 그다음 기대 파일의 차례`() {
        val r = baseline().plusAnswer(answer("x1", "fast", T_MS + 500, "1.0"))
            .run(expect = """{"slow.waitMs.max":{"max":1},"pool.activeMax":{"min":0},"fast.waitMs.max":{"max":1}}""")
        r.assertFail(
            "match.answersWithoutRecord: 1 — 늘 0이어야 한다",
            "slow.waitMs.max: 290.2 — 기대 [null, 1] 밖",
            "fast.waitMs.max: 200.55 — 기대 [null, 1] 밖",
        )
    }

    @Test
    fun `늘 0인 지표는 기대 파일이 범위를 넓혀도 다름이다`() {
        // 늘 0 규칙은 기대 파일이 없어도 적용되므로 기대 파일이 넓혀도 다름이다(1번 규칙).
        val r = baseline().withoutAnswer("f4").run(expect = """{"match.recordsWithoutAnswer":{"max":5}}""")
        r.assertExit(2)
        assertEquals("match.recordsWithoutAnswer: 1 — 늘 0이어야 한다", r.differences().first())
    }

    @Test
    fun `모르는 이름이 아닌 결과별 지표 이름은 받는다`() =
        baseline().run(expect = """{"server.slow.result.acquire-error":{"max":0},"slow.waitedOver100msCount":{"min":1,"max":1}}""").assertPass()

    // ---------- 기대 파일의 입력 오류 (종료 1, 보고를 지운다) ----------

    private fun rejectsExpect(expect: String) = baseline().run(expect = expect).assertInputError()

    @Test fun `기대 파일 - 모르는 지표 이름은 입력 오류`() = rejectsExpect("""{"pool.activeMaxx":{"max":3}}""")
    @Test fun `기대 파일 - 꼴은 비슷하지만 목록 밖인 이름(p90)은 입력 오류`() = rejectsExpect("""{"fast.elapsedMs.p90":{"max":3}}""")
    @Test fun `기대 파일 - JSON이 아니면 입력 오류`() = rejectsExpect("""{"pool.activeMax":""")
    @Test fun `기대 파일 - 빈 객체면 입력 오류`() = rejectsExpect("{}")
    @Test fun `기대 파일 - 객체가 아니면 입력 오류`() = rejectsExpect("""[{"pool.activeMax":{"max":3}}]""")
    @Test fun `기대 파일 - min·max 밖의 키가 있으면 입력 오류`() = rejectsExpect("""{"pool.activeMax":{"min":1,"mean":2}}""")
    @Test fun `기대 파일 - min과 max가 둘 다 없으면 입력 오류`() = rejectsExpect("""{"pool.activeMax":{}}""")
    @Test fun `기대 파일 - 값이 객체가 아니면 입력 오류`() = rejectsExpect("""{"pool.activeMax":2}""")
    @Test fun `기대 파일 - min이 문자열이면 입력 오류`() = rejectsExpect("""{"pool.activeMax":{"min":"1"}}""")
    @Test fun `기대 파일 - max가 null이면 입력 오류`() = rejectsExpect("""{"pool.activeMax":{"min":1,"max":null}}""")
    @Test fun `기대 파일 - min이 max보다 크면 입력 오류`() = rejectsExpect("""{"pool.activeMax":{"min":3,"max":2.999}}""")
    @Test fun `기대 파일 - min = max는 받는다`() = baseline().run(expect = """{"pool.activeMax":{"min":2,"max":2}}""").assertPass()

    @Test
    fun `기대 파일 - 파일이 없으면 입력 오류`() {
        val f = baseline()
        val dir = java.nio.file.Files.createTempDirectory("run-")
        f.writeTo(dir)
        dir.resolve("report.json").toFile().writeText(STALE_REPORT)
        dir.resolve("metrics.tsv").toFile().writeText(STALE_TSV)
        Analyzer.run(dir, listOf("--run", dir.toString(), "--expect", dir.resolve("없는-expect.json").toString())).assertInputError()
    }

    // ---------- 종료 코드의 앞뒤 ----------

    @Test
    fun `입력 오류와 다름이 함께면 입력 오류 종료 1`() {
        // 정답이 서버 기록에 없어 다름(2)이 될 기록 + 모르는 지표 이름(1) → 1, 보고를 쓰지 않는다.
        baseline().plusAnswer(answer("x1", "fast", T_MS + 500, "1.0"))
            .run(expect = """{"no.such.metric":{"max":1}}""").assertInputError()
    }

    @Test
    fun `입력 오류와 다름이 함께면 입력 오류 종료 1 - 입력 파일의 오류`() {
        baseline().plusAnswer(answer("x1", "fast", T_MS + 500, "1.0")).setAnswer("f3", "status", "1000").run().assertInputError()
    }

    // ---------- 새 규칙(문서 a56de03) ----------

    @Test
    fun `늘 0인 지표 셋은 answersWithoutRecord, recordsWithoutAnswer, endpointMismatch의 차례`() {
        // 세 칸을 바꾼다: 기록 없는 정답 x1, 정답 없는 기록 f4, 끝점이 다른 f1.
        val r = baseline().plusAnswer(answer("x1", "fast", T_MS + 500, "1.0")).withoutAnswer("f4")
            .setAnswer("f1", "endpoint", q("slow")).run()
        r.assertFail(
            "match.answersWithoutRecord: 1 — 늘 0이어야 한다",
            "match.recordsWithoutAnswer: 1 — 늘 0이어야 한다",
            "match.endpointMismatch: 1 — 늘 0이어야 한다",
        )
    }

    @Test
    fun `경계는 적힌 수에서 끝의 0과 소수점만 지운다 - 2_0010은 2_001`() =
        baseline().run(expect = """{"pool.activeMax":{"min":2.0010}}""").assertFail("pool.activeMax: 2 — 기대 [2.001, null] 밖")

    @Test
    fun `경계는 적힌 수에서 끝의 0과 소수점만 지운다 - 1_0은 1, 1_50은 1_5`() =
        baseline().run(expect = """{"pool.activeMax":{"min":1.0,"max":1.50}}""").assertFail("pool.activeMax: 2 — 기대 [1, 1.5] 밖")

    @Test
    fun `경계는 반올림하지 않는다 - 소수 넷째 자리 이하도 그대로`() =
        baseline().run(expect = """{"pool.activeMax":{"max":1.99999}}""").assertFail("pool.activeMax: 2 — 기대 [null, 1.99999] 밖")

    @Test
    fun `경계 0_0과 0은 값 0을 통과시킨다`() =
        baseline().run(expect = """{"pool.idleMin":{"min":0.0,"max":0}}""").assertPass()

    @Test
    fun `값 없음의 경계도 같은 표기 - 0_50은 0_5`() =
        baseline().setAnswer("f2", "elapsedMs", "0").run(expect = """{"fast.saturated.waitShare":{"min":0.50}}""")
            .assertFail("fast.saturated.waitShare: 값 없음 — 기대 [0.5, null]")

    @Test
    fun `다름이 있으면 판정 줄 뒤에 다름 줄이 차례대로 온다`() {
        val r = baseline().plusAnswer(answer("x1", "fast", T_MS + 500, "1.0"))
            .run(expect = """{"slow.waitMs.max":{"max":1},"fast.waitMs.max":{"max":1}}""")
        r.assertExit(2)
        val lines = r.stdout.lines().filter { it.isNotEmpty() }
        assertEquals(
            listOf(
                "판정: 기대와 다름",
                "  - match.answersWithoutRecord: 1 — 늘 0이어야 한다",
                "  - slow.waitMs.max: 290.2 — 기대 [null, 1] 밖",
                "  - fast.waitMs.max: 200.55 — 기대 [null, 1] 밖",
            ),
            lines.takeLast(4),
        )
        val verdictAt = lines.indexOf("판정: 기대와 다름")
        val matchAt = lines.indexOfFirst { it.startsWith("slowWaitMatch\t") }
        assertTrue(matchAt in 0 until verdictAt, "짝 줄은 판정 줄 앞")
        assertTrue(lines.take(matchAt).all { it.contains("\t") && !it.startsWith("slowWaitMatch") }, "짝 줄 앞은 지표 줄")
    }

    // ---------- 문서 0171493: 지수 표기의 경계는 지수 없는 10진으로 ----------

    @Test
    fun `지수 표기 경계 - 1e3은 1000`() =
        baseline().run(expect = """{"pool.activeMax":{"min":1e3}}""").assertFail("pool.activeMax: 2 — 기대 [1000, null] 밖")

    @Test
    fun `지수 표기 경계 - 1_5E-4는 0_00015`() =
        baseline().run(expect = """{"pool.activeMax":{"max":1.5E-4}}""").assertFail("pool.activeMax: 2 — 기대 [null, 0.00015] 밖")

    @Test
    fun `지수 표기 경계 - 2E+0과 1_0e1은 2와 10`() =
        baseline().run(expect = """{"pool.activeMax":{"min":2E+0,"max":1.0e1}}""").assertPass()

    @Test
    fun `지수 표기 경계 - 값 없음 문장에도 같은 표기`() =
        baseline().setAnswer("f2", "elapsedMs", "0").run(expect = """{"fast.saturated.waitShare":{"min":5e-1,"max":12E2}}""")
            .assertFail("fast.saturated.waitShare: 값 없음 — 기대 [0.5, 1200]")

    @Test
    fun `지수 표기 경계 받는다 - 1e3 안이면 통과(짝)`() =
        baseline().run(expect = """{"pool.activeMax":{"max":1e3}}""").assertPass()
}
