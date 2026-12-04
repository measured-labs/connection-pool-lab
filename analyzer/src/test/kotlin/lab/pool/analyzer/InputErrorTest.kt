package lab.pool.analyzer

import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertNotEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

// docs/measurement.md 3절 — 입력 오류면 종료 1, `입력 오류: ` 한 줄, report.json·metrics.tsv를 쓰지 않고 있던 것은 지운다.
// 테스트마다 기준 기록(종료 0 — BaselineTest)에서 칸 하나만 바꾼다. 같은 칸의 받아야 하는 쪽은 `받는다`로 짝을 둔다.
class InputErrorTest {

    private fun rejects(f: Fixture) = f.run().assertInputError()

    /** 받는 쪽: 입력 오류가 아니다(종료 0 또는 2) — 보고가 써졌다. */
    private fun accepts(f: Fixture, expectedExit: Int = 0): RunResult {
        val r = f.run()
        r.assertExit(expectedExit)
        r.metrics // metrics.tsv가 써졌고 꼴이 맞다
        return r
    }

    // ---------- 인자 ----------

    private fun dirWithBaseline() = Files.createTempDirectory("run-").also {
        baseline().writeTo(it)
        it.resolve("report.json").writeText(STALE_REPORT)
        it.resolve("metrics.tsv").writeText(STALE_TSV)
    }

    @Test
    fun `인자 - 모르는 인자는 입력 오류`() {
        val d = dirWithBaseline()
        Analyzer.run(d, listOf("--run", d.toString(), "--verbose", "x")).assertInputError()
    }

    @Test
    fun `인자 - run이 없으면 입력 오류`() {
        Analyzer.run(null, emptyList()).assertInputError()
    }

    @Test
    fun `인자 - run의 값이 없으면 입력 오류`() {
        Analyzer.run(null, listOf("--run")).assertInputError()
    }

    @Test
    fun `인자 - run이 두 번이면 같은 폴더라도 입력 오류`() {
        val d = dirWithBaseline()
        Analyzer.run(d, listOf("--run", d.toString(), "--run", d.toString())).assertInputError()
    }

    @Test
    fun `인자 - expect의 값이 없으면 입력 오류`() {
        val d = dirWithBaseline()
        Analyzer.run(d, listOf("--run", d.toString(), "--expect")).assertInputError()
    }

    @Test
    fun `인자 - expect가 두 번이면 입력 오류`() {
        val d = dirWithBaseline()
        val e = Files.createTempFile("e-", ".json").also { it.writeText("""{"pool.activeMax":{"max":10}}""") }
        Analyzer.run(d, listOf("--run", d.toString(), "--expect", e.toString(), "--expect", e.toString())).assertInputError()
    }

    @Test
    fun `인자 - expect를 run 앞에 써도 받는다`() {
        val d = dirWithBaseline()
        val e = Files.createTempFile("e-", ".json").also { it.writeText("""{"pool.activeMax":{"max":10}}""") }
        val r = Analyzer.run(d, listOf("--expect", e.toString(), "--run", d.toString()))
        r.assertExit(0)
    }

    @Test
    fun `인자 - run의 폴더가 없으면 입력 오류`() {
        val d = Files.createTempDirectory("gone-").resolve("없는-폴더")
        Analyzer.run(null, listOf("--run", d.toString())).assertInputError()
    }

    // ---------- 파일 ----------

    private val fileNames = listOf("answers.jsonl", "timings.json", "samples.json", "db-activity.csv", "settings.json")

    @TestFactory
    fun `파일 - 다섯 가운데 하나라도 없으면 입력 오류`() = fileNames.map { name ->
        DynamicTest.dynamicTest("$name 없음") { rejects(baseline().copy(omit = setOf(name))) }
    }

    private fun withFile(name: String, text: String): Fixture = baseline().let {
        when (name) {
            "answers.jsonl" -> it.copy(answersText = text)
            "timings.json" -> it.copy(timingsText = text)
            "samples.json" -> it.copy(samplesText = text)
            "db-activity.csv" -> it.copy(dbText = text)
            "settings.json" -> it.copy(settings = text)
            else -> error(name)
        }
    }

    @TestFactory
    fun `파일 - 비었거나 공백뿐이면 입력 오류`() = fileNames.flatMap { name ->
        listOf(
            DynamicTest.dynamicTest("$name 빈 파일") { rejects(withFile(name, "")) },
            DynamicTest.dynamicTest("$name 공백뿐") { rejects(withFile(name, " \n\t\n  ")) },
        )
    }

    @TestFactory
    fun `파일 - JSON 파일이 JSON이 아니면 입력 오류`() = listOf("timings.json", "samples.json", "settings.json").map { name ->
        DynamicTest.dynamicTest("$name 깨진 JSON") { rejects(withFile(name, "{\"a\": [1, 2")) }
    }

    // ---------- 정답 (2-1) ----------

    @Test fun `정답 - type이 answer가 아니면 입력 오류`() = rejects(baseline().setAnswer("f3", "type", q("result")))
    @Test fun `정답 - 칸 하나가 없으면 입력 오류`() = rejects(baseline().removeAnswerField("f3", "elapsedMs"))
    @Test fun `정답 - 어느 칸이든 null이면 입력 오류`() = rejects(baseline().setAnswer("f3", "status", "null"))
    @Test fun `정답 - requestId가 빈 문자열이면 입력 오류`() = rejects(baseline().setAnswer("f3", "requestId", q("")))
    @Test fun `정답 - requestId가 문자열이 아니면 입력 오류`() = rejects(baseline().setAnswer("f3", "requestId", "17"))
    @Test fun `정답 - endpoint가 fast·slow 밖이면 입력 오류`() = rejects(baseline().setAnswer("f3", "endpoint", q("medium")))
    @Test fun `정답 - sentAtMs가 음수면 입력 오류`() = rejects(baseline().setAnswer("f3", "sentAtMs", "-1"))
    @Test fun `정답 - sentAtMs가 소수점을 쓴 수면 입력 오류`() = rejects(baseline().setAnswer("f3", "sentAtMs", "${T_MS + 449}.0"))
    @Test fun `정답 - sentAtMs가 지수 표기면 입력 오류`() = rejects(baseline().setAnswer("f3", "sentAtMs", "1.000449E6"))
    @Test fun `정답 - status가 999를 넘으면 입력 오류`() = rejects(baseline().setAnswer("f3", "status", "1000"))
    @Test fun `정답 - status가 음수면 입력 오류`() = rejects(baseline().setAnswer("f3", "status", "-1"))
    @Test fun `정답 - status가 문자열이면 입력 오류`() = rejects(baseline().setAnswer("f3", "status", q("200")))
    @Test fun `정답 - status가 소수점을 쓴 수면 입력 오류`() = rejects(baseline().setAnswer("f3", "status", "200.0"))
    @Test fun `정답 - elapsedMs가 음수면 입력 오류`() = rejects(baseline().setAnswer("f3", "elapsedMs", "-0.5"))
    @Test fun `정답 - elapsedMs가 문자열이면 입력 오류`() = rejects(baseline().setAnswer("f3", "elapsedMs", q("2.0")))
    @Test fun `정답 - errorCode가 음수면 입력 오류`() = rejects(baseline().setAnswer("f3", "errorCode", "-1"))
    @Test fun `정답 - errorCode가 소수점을 쓴 수면 입력 오류`() = rejects(baseline().setAnswer("f3", "errorCode", "0.0"))
    @Test fun `정답 - 같은 requestId가 두 줄이면 입력 오류`() = rejects(baseline().setAnswer("f3", "requestId", q("f4")))
    @Test fun `정답 - 줄이 JSON이 아니면 입력 오류`() =
        rejects(baseline().let { it.copy(answersText = it.answersFile() + "{\"type\":\"answer\",\n") })
    @Test fun `정답 - 줄이 객체가 아니면 입력 오류`() =
        rejects(baseline().let { it.copy(answersText = it.answersFile() + "[1,2]\n") })

    @Test fun `정답 받는다 - status 999`() { accepts(baseline().setAnswer("f3", "status", "999")).assertMetric("answers.fast.errors", "1") }
    @Test fun `정답 받는다 - status 0`() { accepts(baseline().setAnswer("f3", "status", "0")).assertMetric("answers.fast.noResponse", "1") }
    @Test fun `정답 받는다 - elapsedMs 0`() { accepts(baseline().setAnswer("f3", "elapsedMs", "0")) }
    @Test fun `정답 받는다 - elapsedMs 정수`() { accepts(baseline().setAnswer("f3", "elapsedMs", "2")) }
    @Test fun `정답 받는다 - errorCode 1050`() { accepts(baseline().setAnswer("f3", "errorCode", "1050")) }
    @Test fun `정답 받는다 - 모르는 칸은 무시한다`() {
        accepts(baseline().setAnswer("f3", "tags", """{"x":null}""")).assertMetric("answers.fast.count", "4")
    }
    @Test fun `정답 받는다 - 빈 줄과 공백뿐인 줄은 건너뛴다`() {
        val f = baseline()
        val lines = f.answers.map { obj(it) }
        val text = "\n" + lines.take(3).joinToString("\n") + "\n   \t\n\n" + lines.drop(3).joinToString("\n") + "\n\n"
        val r = accepts(f.copy(answersText = text))
        r.assertMetrics("answers.fast.count" to "4", "answers.slow.count" to "3")
    }

    @Test fun `정답 - 정답 줄이 0개(빈 줄뿐)면 입력 오류`() = rejects(baseline().copy(answersText = "\n\n"))

    // ---------- 시각 기록 (2-2) ----------

    @Test fun `시각 기록 - 배열이 아니면 입력 오류`() = rejects(baseline().copy(timingsText = """{"timings":[]}"""))
    @Test fun `시각 기록 - 원소가 객체가 아니면 입력 오류`() =
        rejects(baseline().let { it.copy(timingsText = it.timingsFile().removeSuffix("]") + ",7]") })
    @Test fun `시각 기록 - requestId가 빈 문자열이면 입력 오류`() = rejects(baseline().setTiming("f3", "requestId", q("")))
    @Test fun `시각 기록 - endpoint가 fast·slow 밖이면 입력 오류`() = rejects(baseline().setTiming("f3", "endpoint", q("FAST")))
    @Test fun `시각 기록 - 시각이 음수면 입력 오류`() = rejects(baseline().setTiming("f3", "startUs", "-1"))
    @Test fun `시각 기록 - 시각이 소수점을 쓴 수면 입력 오류`() = rejects(baseline().setTiming("f3", "endUs", "${B_US + 451_100}.0"))
    @Test fun `시각 기록 - 필수 시각 칸이 없으면 입력 오류`() = rejects(baseline().removeTimingField("f3", "acquireEndUs"))
    @Test fun `시각 기록 - 필수 시각 칸이 null이면 입력 오류`() = rejects(baseline().setTiming("f3", "endUs", "null"))
    @Test fun `시각 기록 - result가 넷 밖이면 입력 오류`() = rejects(baseline().setTiming("f3", "result", q("timeout")))
    @Test fun `시각 기록 - ok인데 query 칸이 null이면 입력 오류`() = rejects(baseline().setTiming("f3", "queryEndUs", "null"))
    @Test fun `시각 기록 - query-error인데 query 칸이 없으면 입력 오류`() =
        rejects(baseline().setTiming("f3", "result", q("query-error")).removeTimingField("f3", "queryStartUs"))
    @Test fun `시각 기록 - acquire-timeout인데 query 칸에 값이 있으면 입력 오류`() =
        rejects(baseline().setTiming("f3", "result", q("acquire-timeout")))
    @Test fun `시각 기록 - acquire-error인데 query 칸에 값이 있으면 입력 오류`() =
        rejects(baseline().setTiming("f3", "result", q("acquire-error")))
    @Test fun `시각 기록 - startUs가 acquireStartUs보다 늦으면 입력 오류`() = rejects(baseline().setTimingUs("f3", "startUs", 450_001))
    @Test fun `시각 기록 - acquireEndUs가 acquireStartUs보다 이르면 입력 오류`() = rejects(baseline().setTimingUs("f3", "acquireEndUs", 449_999))
    @Test fun `시각 기록 - queryStartUs가 acquireEndUs보다 이르면 입력 오류`() = rejects(baseline().setTimingUs("f3", "queryStartUs", 450_199))
    @Test fun `시각 기록 - queryEndUs가 queryStartUs보다 이르면 입력 오류`() = rejects(baseline().setTimingUs("f3", "queryEndUs", 450_199))
    @Test fun `시각 기록 - endUs가 queryEndUs보다 이르면 입력 오류`() = rejects(baseline().setTimingUs("f3", "endUs", 450_999))
    @Test fun `시각 기록 - query 칸이 없을 때 endUs가 acquireEndUs보다 이르면 입력 오류`() {
        val f = baseline().setTiming("f3", "result", q("acquire-timeout"))
            .setTiming("f3", "queryStartUs", "null").setTiming("f3", "queryEndUs", "null")
        f.run().assertExit(0) // 짝: 여기까지는 유효하다
        rejects(f.setTimingUs("f3", "endUs", 450_199))
    }
    @Test fun `시각 기록 - 같은 requestId가 둘이면 끝점이 달라도 입력 오류`() = rejects(baseline().setTiming("f1", "requestId", q("s1")))

    @Test fun `시각 기록 받는다 - 빈 배열(정답만 남아 다름 종료 2)`() {
        val r = accepts(baseline().copy(timingsText = "[]"), expectedExit = 2)
        r.assertMetrics("server.fast.count" to "0", "match.answersWithoutRecord" to "7")
    }
    @Test fun `시각 기록 받는다 - 이웃한 시각이 같아도 된다`() {
        accepts(baseline().setTimingUs("f3", "startUs", 450_000).setTimingUs("f3", "endUs", 451_000))
    }
    @Test fun `시각 기록 받는다 - acquire-timeout이면 query 칸이 없어도 된다`() {
        val r = accepts(baseline().setTiming("f3", "result", q("acquire-timeout"))
            .removeTimingField("f3", "queryStartUs").removeTimingField("f3", "queryEndUs"))
        r.assertMetric("server.fast.result.acquire-timeout", "1")
    }
    @Test fun `시각 기록 받는다 - 모르는 칸은 무시한다`() { accepts(baseline().setTiming("f3", "thread", q("http-nio-1"))) }

    // ---------- 풀 표본 (2-3) ----------

    @Test fun `풀 표본 - 객체가 아니면 입력 오류`() = rejects(baseline().copy(samplesText = "[]"))
    @Test fun `풀 표본 - intervalMs가 0이면 입력 오류`() = rejects(baseline().copy(intervalMs = "0"))
    @Test fun `풀 표본 - intervalMs가 소수점을 쓴 수면 입력 오류`() = rejects(baseline().copy(intervalMs = "50.0"))
    @Test fun `풀 표본 받는다 - intervalMs 1`() { accepts(baseline().copy(intervalMs = "1")).assertMetric("pool.sampleIntervalMs", "1") }
    @Test fun `풀 표본 - overflow가 불이 아니면 입력 오류`() = rejects(baseline().copy(overflow = q("false")))
    @Test fun `풀 표본 - overflow가 true면 입력 오류`() = rejects(baseline().copy(overflow = "true"))
    @Test fun `풀 표본 - samples가 비었으면 입력 오류`() = rejects(baseline().copy(samples = emptyList()))
    @Test fun `풀 표본 - samples가 배열이 아니면 입력 오류`() =
        rejects(baseline().copy(samplesText = """{"intervalMs":50,"overflow":false,"samples":{}}"""))
    @Test fun `풀 표본 - 표본의 값이 음수면 입력 오류`() = rejects(baseline().setSample(2, "active", "-1"))
    @Test fun `풀 표본 - 표본의 값이 소수점을 쓴 수면 입력 오류`() = rejects(baseline().setSample(2, "idle", "0.0"))
    @Test fun `풀 표본 - 표본의 칸이 없으면 입력 오류`() =
        rejects(baseline().copy(samples = baseline().samples.mapIndexed { i, s -> if (i == 2) s - "awaiting" else s }))
    @Test fun `풀 표본 - atMs가 앞 표본보다 이르면 입력 오류`() = rejects(baseline().setSample(2, "atMs", "${T_MS + 99}"))
    @Test fun `풀 표본 받는다 - atMs가 앞 표본과 같아도 된다`() { accepts(baseline().setSample(2, "atMs", "${T_MS + 100}")) }

    // 표본이 부하를 덮는지: 첫 atMs ≤ min sentAtMs, 마지막 atMs ≥ max(sentAtMs + elapsedMs). 같음은 받는다.
    @Test fun `덮기 받는다 - 첫 표본이 가장 이른 sentAtMs와 같다`() { accepts(baseline().setAnswer("f1", "sentAtMs", "$T_MS")) }
    @Test fun `덮기 - 첫 표본이 가장 이른 sentAtMs보다 늦으면 입력 오류`() = rejects(baseline().setAnswer("f1", "sentAtMs", "${T_MS - 1}"))
    @Test fun `덮기 받는다 - 마지막 표본이 sentAtMs+elapsedMs의 최대와 같다`() { accepts(baseline().setAnswer("f4", "elapsedMs", "101")) }
    @Test fun `덮기 - 마지막 표본이 sentAtMs+elapsedMs의 최대보다 이르면 입력 오류`() = rejects(baseline().setAnswer("f4", "elapsedMs", "101.5"))

    // ---------- DB 표본 (2-4) ----------

    private fun db(vararg lines: String) = baseline().copy(dbText = lines.joinToString("\n") + "\n")
    private val r1 = "${T_MS},0,2,0,2"
    private val r2 = "${T_MS + 400},2,0,0,2"

    @Test fun `DB 표본 - 머리 줄이 다르면 입력 오류`() = rejects(db("at_ms,active,idle,total", r1, r2))
    @Test fun `DB 표본 - 머리 줄의 칸 차례가 다르면 입력 오류`() = rejects(db("at_ms,idle,active,idle_in_transaction,total", r1, r2))
    @Test fun `DB 표본 - 표본 줄이 0개면 입력 오류`() = rejects(db(DB_HEADER))
    @Test fun `DB 표본 - 칸이 넷이면 입력 오류`() = rejects(db(DB_HEADER, r1, "${T_MS + 400},2,0,2"))
    @Test fun `DB 표본 - 칸이 여섯이면 입력 오류`() = rejects(db(DB_HEADER, r1, "$r2,1"))
    @Test fun `DB 표본 - 음수면 입력 오류`() = rejects(db(DB_HEADER, r1, "${T_MS + 400},-2,0,0,2"))
    @Test fun `DB 표본 - 10진 정수가 아니면 입력 오류`() = rejects(db(DB_HEADER, r1, "${T_MS + 400},2.0,0,0,2"))
    @Test fun `DB 표본 - at_ms가 앞 줄보다 이르면 입력 오류`() = rejects(db(DB_HEADER, r2, r1))
    @Test fun `DB 표본 받는다 - at_ms가 앞 줄과 같아도 된다`() { accepts(db(DB_HEADER, r1, "${T_MS},2,0,0,3")).assertMetric("db.totalMax", "3") }
    @Test fun `DB 표본 받는다 - 빈 줄은 건너뛰고 머리 줄은 빈 줄을 뺀 첫 줄이다`() {
        accepts(baseline().copy(dbText = "\n\n$DB_HEADER\n\n$r1\n\n$r2\n\n")).assertMetric("db.activeMax", "2")
    }

    // ---------- 설정 (2-5) ----------

    @Test fun `설정 - 객체가 아니면 입력 오류`() = rejects(baseline().copy(settings = "[2]"))
    @Test fun `설정 - hikari가 없으면 입력 오류`() = rejects(baseline().copy(settings = """{"tomcat":{}}"""))
    @Test fun `설정 - hikari가 객체가 아니면 입력 오류`() = rejects(baseline().copy(settings = """{"hikari":2}"""))
    @Test fun `설정 - maximumPoolSize가 없으면 입력 오류`() = rejects(baseline().copy(settings = """{"hikari":{"poolName":"lab"}}"""))
    @Test fun `설정 - maximumPoolSize가 0이면 입력 오류`() = rejects(baseline().copy(settings = """{"hikari":{"maximumPoolSize":0}}"""))
    @Test fun `설정 - maximumPoolSize가 소수점을 쓴 수면 입력 오류`() = rejects(baseline().copy(settings = """{"hikari":{"maximumPoolSize":2.0}}"""))
    @Test fun `설정 - maximumPoolSize가 문자열이면 입력 오류`() = rejects(baseline().copy(settings = """{"hikari":{"maximumPoolSize":"2"}}"""))
    @Test fun `설정 받는다 - maximumPoolSize 1`() {
        accepts(baseline().copy(settings = """{"hikari":{"maximumPoolSize":1}}""")).assertMetric("pool.maximumPoolSize", "1")
    }
    @Test fun `설정 받는다 - 다른 칸은 없어도 된다`() {
        val r = baseline().copy(settings = """{"hikari":{"maximumPoolSize":2}}""").run()
        assertNotEquals(1, r.exit)
        r.assertExit(0)
    }
}
