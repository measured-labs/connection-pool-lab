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
    @Test fun `시각 기록 - result가 넷 밖이면 입력 오류`() =
        rejects(baseline().setTiming("f3", "result", q("timeout")).setTiming("f3", "errorClass", q("java.sql.SQLException")))
    @Test fun `시각 기록 - ok인데 query 칸이 null이면 입력 오류`() = rejects(baseline().setTiming("f3", "queryEndUs", "null"))
    @Test fun `시각 기록 - query-error인데 query 칸이 없으면 입력 오류`() =
        rejects(baseline().setResult("f3", "query-error").removeTimingField("f3", "queryStartUs"))
    @Test fun `시각 기록 - acquire-timeout인데 query 칸에 값이 있으면 입력 오류`() = rejects(
        baseline().setResult("f3", "acquire-timeout").setTimingUs("f3", "queryStartUs", 450_200).setTimingUs("f3", "queryEndUs", 451_000))
    @Test fun `시각 기록 - acquire-error인데 query 칸에 값이 있으면 입력 오류`() = rejects(
        baseline().setResult("f3", "acquire-error").setTimingUs("f3", "queryEndUs", 451_000))
    @Test fun `시각 기록 - startUs가 acquireStartUs보다 늦으면 입력 오류`() = rejects(baseline().setTimingUs("f3", "startUs", 450_001))
    @Test fun `시각 기록 - acquireEndUs가 acquireStartUs보다 이르면 입력 오류`() = rejects(baseline().setTimingUs("f3", "acquireEndUs", 449_999))
    @Test fun `시각 기록 - queryStartUs가 acquireEndUs보다 이르면 입력 오류`() = rejects(baseline().setTimingUs("f3", "queryStartUs", 450_199))
    @Test fun `시각 기록 - queryEndUs가 queryStartUs보다 이르면 입력 오류`() = rejects(baseline().setTimingUs("f3", "queryEndUs", 450_199))
    @Test fun `시각 기록 - endUs가 queryEndUs보다 이르면 입력 오류`() = rejects(baseline().setTimingUs("f3", "endUs", 450_999))
    @Test fun `시각 기록 - query 칸이 없을 때 endUs가 acquireEndUs보다 이르면 입력 오류`() {
        val f = baseline().setResult("f3", "acquire-timeout")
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
        val r = accepts(baseline().setResult("f3", "acquire-timeout")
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

    // 풀 표본이 부하를 덮는지: 첫 atMs ≤ min sentAtMs(T+4), 마지막 atMs ≥ max(sentAtMs + elapsedMs)(T+702). 같음은 받는다.
    // 정답이 아니라 풀 표본의 atMs를 바꾼다 — DB 표본(T..T+800)은 그대로 덮으므로 DB 규칙에 먼저 걸리지 않는다.
    @Test fun `풀 덮기 받는다 - 첫 표본이 가장 이른 sentAtMs와 같다`() { accepts(baseline().setSample(0, "atMs", "${T_MS + 4}")) }
    @Test fun `풀 덮기 - 첫 표본이 가장 이른 sentAtMs보다 늦으면 입력 오류`() = rejects(baseline().setSample(0, "atMs", "${T_MS + 5}"))
    @Test fun `풀 덮기 받는다 - 마지막 표본이 sentAtMs+elapsedMs의 최대와 같다`() { accepts(baseline().setSample(4, "atMs", "${T_MS + 702}")) }
    @Test fun `풀 덮기 - 마지막 표본이 sentAtMs+elapsedMs의 최대보다 이르면 입력 오류`() = rejects(baseline().setSample(4, "atMs", "${T_MS + 701}"))
    @Test fun `풀 덮기 - 소수 elapsedMs도 견준다 - 마지막 표본 T+702가 T+702_5보다 이르다`() =
        // 위 '같다'의 짝 — 같은 표본에 f4의 elapsedMs만 3.5로(DB 표본 T+800은 여전히 덮는다).
        rejects(baseline().setSample(4, "atMs", "${T_MS + 702}").setAnswer("f4", "elapsedMs", "3.5"))

    // ---------- DB 표본 (2-4) ----------

    // 기준 기록의 DB 표본: r1(T) · r2(T+300) · r3(T+800) — 부하(T+4..T+702)를 덮는다. 꼴을 깨는 줄은 가운데에 두어
    // "DB 표본이 부하를 덮지 않음"에 먼저 걸리지 않게 한다.
    private fun db(vararg lines: String) = baseline().copy(dbText = lines.joinToString("\n") + "\n")
    private val r1 = "${T_MS},0,2,0,2"
    private val r2 = "${T_MS + 300},2,0,0,2"
    private val r3 = "${T_MS + 800},1,1,0,3"

    @Test fun `DB 표본 받는다 - 기준 기록의 세 줄(짝)`() { accepts(db(DB_HEADER, r1, r2, r3)).assertMetric("db.sampleGapMaxMs", "500") }
    @Test fun `DB 표본 - 머리 줄이 다르면 입력 오류`() = rejects(db("at_ms,active,idle,total", r1, r2, r3))
    @Test fun `DB 표본 - 머리 줄의 칸 차례가 다르면 입력 오류`() = rejects(db("at_ms,idle,active,idle_in_transaction,total", r1, r2, r3))
    @Test fun `DB 표본 - 표본 줄이 0개면 입력 오류`() = rejects(db(DB_HEADER))
    @Test fun `DB 표본 - 칸이 넷이면 입력 오류`() = rejects(db(DB_HEADER, r1, "${T_MS + 300},2,0,2", r3))
    @Test fun `DB 표본 - 칸이 여섯이면 입력 오류`() = rejects(db(DB_HEADER, r1, "$r2,1", r3))
    @Test fun `DB 표본 - 음수면 입력 오류`() = rejects(db(DB_HEADER, r1, "${T_MS + 300},-2,0,0,2", r3))
    @Test fun `DB 표본 - 10진 정수가 아니면 입력 오류`() = rejects(db(DB_HEADER, r1, "${T_MS + 300},2.0,0,0,2", r3))
    @Test fun `DB 표본 - at_ms가 앞 줄보다 이르면 입력 오류`() = rejects(db(DB_HEADER, r1, "${T_MS + 500},0,2,0,2", r2, r3))
    @Test fun `DB 표본 받는다 - at_ms가 앞 줄과 같아도 된다`() {
        accepts(db(DB_HEADER, r1, "${T_MS},2,0,0,4", r3)).assertMetrics("db.totalMax" to "4", "db.sampleGapMaxMs" to "800")
    }
    @Test fun `DB 표본 받는다 - 빈 줄은 건너뛰고 머리 줄은 빈 줄을 뺀 첫 줄이다`() {
        accepts(baseline().copy(dbText = "\n\n$DB_HEADER\n\n$r1\n\n$r2\n\n$r3\n\n")).assertMetric("db.activeMax", "2")
    }

    // DB 표본이 부하를 덮는지(3절 — 풀 표본과 같은 규칙을 at_ms로). 같음은 받는다. 풀 표본(T..T+800)은 그대로 덮는다.
    @Test fun `DB 덮기 받는다 - 첫 줄이 가장 이른 sentAtMs와 같다`() { accepts(db(DB_HEADER, "${T_MS + 4},0,2,0,2", r2, r3)) }
    @Test fun `DB 덮기 - 첫 줄이 가장 이른 sentAtMs보다 늦으면 입력 오류`() = rejects(db(DB_HEADER, "${T_MS + 5},0,2,0,2", r2, r3))
    @Test fun `DB 덮기 받는다 - 마지막 줄이 sentAtMs+elapsedMs의 최대와 같다`() { accepts(db(DB_HEADER, r1, r2, "${T_MS + 702},1,1,0,3")) }
    @Test fun `DB 덮기 - 마지막 줄이 sentAtMs+elapsedMs의 최대보다 이르면 입력 오류`() = rejects(db(DB_HEADER, r1, r2, "${T_MS + 701},1,1,0,3"))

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

    // ---------- 새 규칙(문서 a56de03) ----------

    // 2-1: errorCode 칸이 없으면 입력 오류(다른 칸과 같다).
    @Test fun `정답 - errorCode 칸이 없으면 입력 오류`() = rejects(baseline().removeAnswerField("f3", "errorCode"))

    // 2-2: result와 오류 칸의 짝. 짝의 받는 쪽 = 기준 기록(ok, 둘 다 null)과 아래 `받는다`.
    private fun queryError() = baseline().setResult("f3", "query-error")

    @Test fun `오류 칸 받는다 - query-error에 errorClass가 있고 sqlState가 null`() {
        accepts(queryError()).assertMetric("server.fast.result.query-error", "1")
    }
    @Test fun `오류 칸 받는다 - sqlState가 문자열`() { accepts(queryError().setTiming("f3", "sqlState", q("57014"))) }
    @Test fun `오류 칸 받는다 - sqlState 칸이 없어도 된다`() { accepts(queryError().removeTimingField("f3", "sqlState")) }
    @Test fun `오류 칸 받는다 - ok면 두 칸이 없어도 된다`() {
        accepts(baseline().removeTimingField("f3", "errorClass").removeTimingField("f3", "sqlState"))
    }
    @Test fun `오류 칸 - ok인데 errorClass가 문자열이면 입력 오류`() = rejects(baseline().setTiming("f3", "errorClass", q("java.sql.SQLException")))
    @Test fun `오류 칸 - ok인데 sqlState가 문자열이면 입력 오류`() = rejects(baseline().setTiming("f3", "sqlState", q("57014")))
    @Test fun `오류 칸 - ok가 아닌데 errorClass 칸이 없으면 입력 오류`() = rejects(queryError().removeTimingField("f3", "errorClass"))
    @Test fun `오류 칸 - ok가 아닌데 errorClass가 null이면 입력 오류`() = rejects(queryError().setTiming("f3", "errorClass", "null"))
    @Test fun `오류 칸 - acquire-timeout인데 errorClass가 null이면 입력 오류`() =
        rejects(baseline().setResult("f3", "acquire-timeout").setTiming("f3", "errorClass", "null"))
    @Test fun `오류 칸 - errorClass가 빈 문자열이면 입력 오류`() = rejects(queryError().setTiming("f3", "errorClass", q("")))
    @Test fun `오류 칸 - errorClass가 문자열이 아니면 입력 오류`() = rejects(queryError().setTiming("f3", "errorClass", "17"))
    @Test fun `오류 칸 - sqlState가 빈 문자열이면 입력 오류`() = rejects(queryError().setTiming("f3", "sqlState", q("")))
    @Test fun `오류 칸 - sqlState가 수면 입력 오류`() = rejects(queryError().setTiming("f3", "sqlState", "57014"))

    // 3절 파일: UTF-8로 읽지 못함. 나쁜 바이트를 JSON 문자열 안(모르는 칸의 값)에 넣는다 — 느슨하게(대체 문자로) 읽으면
    // 유효한 입력이 되므로, 통과하려면 UTF-8 검사가 있어야 한다. 짝: 같은 자리에 올바른 UTF-8 한국어.
    private val marker = "@@MARK@@"
    private fun withBytes(f: Fixture, name: String, text: String, bytes: ByteArray): Fixture {
        val i = text.indexOf(marker)
        check(i >= 0)
        val out = text.substring(0, i).toByteArray() + bytes + text.substring(i + marker.length).toByteArray()
        return f.copy(rawFiles = mapOf(name to out))
    }
    private val badUtf8 = byteArrayOf(0x61, 0xFF.toByte(), 0x62)
    private val goodUtf8 = "가나".toByteArray(Charsets.UTF_8)

    private fun utf8Case(name: String, bytes: ByteArray): Fixture = when (name) {
        "answers.jsonl" -> baseline().setAnswer("f3", "note", q(marker)).let { withBytes(it, name, it.answersFile(), bytes) }
        "timings.json" -> baseline().setTiming("f3", "note", q(marker)).let { withBytes(it, name, it.timingsFile(), bytes) }
        "samples.json" -> baseline().setSample(2, "note", q(marker)).let { withBytes(it, name, it.samplesFile(), bytes) }
        "settings.json" -> baseline().copy(settings = """{"hikari":{"poolName":"$marker","maximumPoolSize":2}}""")
            .let { withBytes(it, name, it.settings, bytes) }
        else -> error(name)
    }

    @TestFactory
    fun `파일 - UTF-8로 읽지 못하면 입력 오류, 올바른 UTF-8은 받는다`() =
        // samples.json은 2-3절이 모르는 칸을 무시하게 정해(문서 0171493) 표본의 모르는 칸에 넣는다.
        // db-activity.csv·기대 파일은 모르는 칸이나 자유 문자열 자리가 문서에 없어 나쁜 바이트를 다른 규칙과 떼어 넣을 수 없다.
        listOf("answers.jsonl", "timings.json", "samples.json", "settings.json").flatMap { name ->
            listOf(
                DynamicTest.dynamicTest("$name 나쁜 바이트") { rejects(utf8Case(name, badUtf8)) },
                DynamicTest.dynamicTest("$name 한국어(받는다)") { accepts(utf8Case(name, goodUtf8)) },
            )
        }

    // 3절 지우는 곳: `--run` 바로 뒤의 값마다 그 폴더. 바로 뒤의 값이 없으면 지우지 않는다.
    private fun staleExists(d: java.nio.file.Path) =
        listOf("report.json", "metrics.tsv").map { java.nio.file.Files.exists(d.resolve(it)) }

    @Test
    fun `지우는 곳 - run이 두 번이면 두 폴더 모두 지운다`() {
        val a = dirWithBaseline()
        val b = dirWithBaseline()
        val r = Analyzer.run(a, listOf("--run", a.toString(), "--run", b.toString()))
        r.assertInputError()
        kotlin.test.assertEquals(listOf(false, false), staleExists(b), "둘째 --run 폴더의 보고")
    }

    @Test
    fun `지우는 곳 - run이 맨 끝이면 앞의 폴더 값을 지우지 않는다`() {
        val a = dirWithBaseline()
        val r = Analyzer.run(null, listOf(a.toString(), "--run"))
        r.assertInputError()
        kotlin.test.assertEquals(listOf(true, true), staleExists(a), "--run 바로 뒤가 아닌 폴더의 보고는 남는다")
    }

    @Test
    fun `지우는 곳 - run이 없으면 expect 뒤의 폴더도 지우지 않는다`() {
        val a = dirWithBaseline()
        val r = Analyzer.run(null, listOf("--expect", a.toString()))
        r.assertInputError()
        kotlin.test.assertEquals(listOf(true, true), staleExists(a))
    }

    @Test
    fun `지우는 곳 - 보고 두 파일만 지우고 다른 파일은 남긴다`() {
        val f = baseline().setAnswer("f3", "status", "1000")
        val d = Files.createTempDirectory("run-")
        f.writeTo(d)
        d.resolve("report.json").writeText(STALE_REPORT)
        d.resolve("metrics.tsv").writeText(STALE_TSV)
        d.resolve("analyzer-stdout.txt").writeText("old")
        Analyzer.run(d, listOf("--run", d.toString())).assertInputError()
        val left = listOf("answers.jsonl", "timings.json", "samples.json", "db-activity.csv", "settings.json", "analyzer-stdout.txt")
            .filter { Files.exists(d.resolve(it)) }
        kotlin.test.assertEquals(6, left.size, "남은 파일: $left")
    }

    // 3절: 분석기 자신의 예외 — `분석기 오류: <예외 클래스>: <메시지>` 한 줄, 종료 1, 보고를 쓰지 않는다.
    // 입구: 입력은 유효하지만 report.json 자리에 비지 않은 폴더가 있어 덮어쓰기·지우기가 실패한다(가정 — 보고 참고).
    @Test
    fun `분석기 오류 - 보고를 쓰지 못하면 분석기 오류 한 줄과 종료 1`() {
        val d = Files.createTempDirectory("run-")
        baseline().writeTo(d)
        Files.createDirectories(d.resolve("report.json").resolve("안"))
        d.resolve("report.json").resolve("안").resolve("x").writeText("x")
        val r = Analyzer.run(d, listOf("--run", d.toString()))
        println("분석기 오류 까닭: " + r.stderr)
        r.assertExit(1)
        kotlin.test.assertTrue(
            r.stderr.lines().any { Regex("""^분석기 오류: [\w.$]+: .*""").matches(it) },
            "표준 오류에 '분석기 오류: <예외 클래스>: <메시지>' 줄이 없다: ${r.stderr}",
        )
        kotlin.test.assertTrue(r.stderr.lines().none { it.startsWith("입력 오류: ") }, "입력 오류가 아니다")
        kotlin.test.assertFalse(Files.exists(d.resolve("metrics.tsv")), "분석기 오류인데 metrics.tsv가 남았다")
    }

    // ---------- 문서 0171493 ----------

    // 2-3: 풀 표본의 모르는 칸은 무시한다(객체와 표본 모두). 받는 쪽: 종료 0이고 지표가 기준 기록과 같다.
    @Test
    fun `풀 표본 받는다 - 객체와 표본의 모르는 칸은 무시하고 지표가 같다`() {
        val b = baseline()
        val f = b.copy(samples = b.samples.mapIndexed { i, s -> if (i == 1) s + ("phase" to q("load")) else s })
        val text = f.samplesFile().removeSuffix("}") + ""","sampler":{"thread":"pool-sampler"}}"""
        val r = accepts(f.copy(samplesText = text))
        kotlin.test.assertEquals(BaselineTest.EXPECTED_TSV.joinToString("") { (k, v) -> "$k\t$v\n" }, r.tsvText)
    }

    @Test
    fun `풀 표본 - 모르는 칸을 더해도 아는 칸의 꼴 검사는 그대로(짝)`() =
        rejects(baseline().setSample(1, "phase", q("load")).setSample(1, "active", q("2")))

    // 3절 지우는 곳: `--`로 시작하는 값은 폴더가 아니라 빠진 값으로 본다 — 그 이름의 폴더가 있어도 지우지 않는다.
    private fun staleDir(parent: java.nio.file.Path, name: String) = parent.resolve(name).also {
        Files.createDirectories(it)
        it.resolve("report.json").writeText(STALE_REPORT)
        it.resolve("metrics.tsv").writeText(STALE_TSV)
    }

    @Test
    fun `지우는 곳 - run 뒤가 --expect면 그 이름의 폴더도 지우지 않는다`() {
        val cwd = Files.createTempDirectory("cwd-")
        val named = staleDir(cwd, "--expect")
        val x = Files.createTempFile("e-", ".json").also { it.writeText("""{"pool.activeMax":{"max":10}}""") }
        val r = Analyzer.run(null, listOf("--run", "--expect", x.toString()), cwd = cwd)
        r.assertInputError()
        kotlin.test.assertEquals(listOf(true, true), staleExists(named), "'--expect' 폴더의 보고는 남아야 한다")
    }

    @Test
    fun `지우는 곳 - run 뒤가 모두 --로 시작하면 지우지 않는다`() {
        val cwd = Files.createTempDirectory("cwd-")
        val a = staleDir(cwd, "--verbose")
        val b = staleDir(cwd, "--run")
        val r = Analyzer.run(null, listOf("--run", "--run", "--verbose"), cwd = cwd)
        r.assertInputError()
        kotlin.test.assertEquals(listOf(true, true, true, true), staleExists(a) + staleExists(b))
    }

    @Test
    fun `지우는 곳 - run 폴더 뒤의 모르는 인자(값 없음)는 그 폴더를 지운다(짝)`() {
        val d = dirWithBaseline()
        Analyzer.run(d, listOf("--run", d.toString(), "--unknown")).assertInputError()
    }

    @Test
    fun `지우는 곳 - 점 상대 경로는 부른 곳의 폴더로 보고 지운다`() {
        val d = dirWithBaseline()
        Analyzer.run(d, listOf("--run", ".", "--unknown"), cwd = d).assertInputError()
    }

    @Test
    fun `지우는 곳 - 점점 상대 경로는 부른 곳의 위 폴더로 보고 지운다`() {
        val d = dirWithBaseline()
        val sub = Files.createDirectories(d.resolve("sub"))
        val inner = staleDir(d, "sub") // 부른 곳 자신의 보고는 남아야 한다
        Analyzer.run(d, listOf("--run", "..", "--unknown"), cwd = sub).assertInputError()
        kotlin.test.assertEquals(listOf(true, true), staleExists(inner), "부른 곳(sub)의 보고는 지우지 않는다")
        kotlin.test.assertEquals(sub, inner)
    }

    @Test
    fun `점 상대 경로 받는다 - 유효한 실행 폴더면 종료 0이고 그 폴더에 보고를 쓴다`() {
        val d = dirWithBaseline()
        val r = Analyzer.run(d, listOf("--run", "."), cwd = d)
        r.assertExit(0)
        kotlin.test.assertEquals(BaselineTest.EXPECTED_TSV.joinToString("") { (k, v) -> "$k\t$v\n" }, r.tsvText)
    }
}
