package lab.pool.analyzer

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

// 분석기의 테스트 도구. 계약 = docs/measurement.md. 구현을 보지 않고 명령줄 진입점(build.gradle.kts의 mainClass)을
// 따로 띄운 프로세스로 부른다 — 종료 코드·표준 출력·표준 오류·실행 폴더의 파일을 그대로 본다.

/** 칸 이름 → 그 칸의 JSON 원문(형이 틀린 값도 넣을 수 있게 원문으로 든다). */
typealias Fields = Map<String, String>

fun q(s: String) = "\"$s\""

fun obj(f: Fields) = f.entries.joinToString(",", "{", "}") { (k, v) -> "${q(k)}:$v" }

/** 기준 시각: 벽시계 ms. 앱의 μs = (T_MS × 1000) + 오프셋. */
const val T_MS = 1_000_000L
const val B_US = T_MS * 1000

fun answer(id: String, ep: String, sentAtMs: Long, elapsedMs: String, status: Int = 200, errorCode: Int = 0): Fields =
    linkedMapOf(
        "type" to q("answer"), "requestId" to q(id), "endpoint" to q(ep), "sentAtMs" to "$sentAtMs",
        "status" to "$status", "elapsedMs" to elapsedMs, "errorCode" to "$errorCode",
    )

/** 2-2절: `ok`가 아닌 기록에는 errorClass(비지 않은 문자열)가 꼭 있다. 결과마다 그럴듯한 예외 이름. */
fun defaultErrorClass(result: String): String? = when (result) {
    "ok" -> null
    "acquire-timeout" -> "java.sql.SQLTransientConnectionException"
    "acquire-error" -> "java.sql.SQLException"
    else -> "org.postgresql.util.PSQLException"
}

/** 시각은 B_US로부터의 μs 오프셋. errorClass·sqlState는 `ok`면 null, 아니면 errorClass = 결과에 맞는 이름, sqlState = null. */
fun timing(
    id: String, ep: String, start: Long, acqS: Long, acqE: Long, qS: Long?, qE: Long?, end: Long, result: String = "ok",
): Fields = linkedMapOf(
    "requestId" to q(id), "endpoint" to q(ep),
    "startUs" to "${B_US + start}", "acquireStartUs" to "${B_US + acqS}", "acquireEndUs" to "${B_US + acqE}",
    "queryStartUs" to (qS?.let { "${B_US + it}" } ?: "null"), "queryEndUs" to (qE?.let { "${B_US + it}" } ?: "null"),
    "endUs" to "${B_US + end}", "result" to q(result),
    "errorClass" to (defaultErrorClass(result)?.let { q(it) } ?: "null"), "sqlState" to "null",
)

fun sample(atMs: Long, active: Int, idle: Int, awaiting: Int, total: Int): Fields = linkedMapOf(
    "atMs" to "$atMs", "active" to "$active", "idle" to "$idle", "awaiting" to "$awaiting", "total" to "$total",
)

const val DB_HEADER = "at_ms,active,idle,idle_in_transaction,total"

data class Fixture(
    val answers: List<Fields>,
    val timings: List<Fields>,
    val samples: List<Fields>,
    val intervalMs: String = "50",
    val overflow: String = "false",
    val dbLines: List<String>,
    val settings: String,
    // 파일 전체를 바꿀 때(꼴이 틀린 파일) — null이면 위 칸에서 만든다.
    val answersText: String? = null,
    val timingsText: String? = null,
    val samplesText: String? = null,
    val dbText: String? = null,
    val omit: Set<String> = emptySet(),
    // 바이트를 그대로 쓸 파일(UTF-8이 아닌 바이트 등) — 위에서 만든 내용을 덮는다.
    val rawFiles: Map<String, ByteArray> = emptyMap(),
) {
    private fun Fields.id() = this["requestId"]

    fun setAnswer(id: String, field: String, raw: String) =
        copy(answers = answers.map { if (it.id() == q(id)) LinkedHashMap(it).apply { put(field, raw) } else it })

    fun removeAnswerField(id: String, field: String) =
        copy(answers = answers.map { if (it.id() == q(id)) LinkedHashMap(it).apply { remove(field) } else it })

    fun withoutAnswer(id: String) = copy(answers = answers.filter { it.id() != q(id) })

    fun plusAnswer(a: Fields) = copy(answers = answers + a)

    fun setTiming(id: String, field: String, raw: String) =
        copy(timings = timings.map { if (it.id() == q(id)) LinkedHashMap(it).apply { put(field, raw) } else it })

    fun setTimingUs(id: String, field: String, offsetUs: Long) = setTiming(id, field, "${B_US + offsetUs}")

    /**
     * 결과를 바꾸면서 2-2절의 짝을 지킨다: errorClass는 결과에 맞게(ok면 null), acquire-*면 query 칸을 null로.
     * (query-error는 query 칸을 그대로 둔다.) 한 칸만 틀리게 하려는 입력 오류 테스트가 다른 규칙에 먼저 걸리지 않게.
     */
    fun setResult(id: String, result: String): Fixture {
        var f = setTiming(id, "result", q(result))
            .setTiming(id, "errorClass", defaultErrorClass(result)?.let { q(it) } ?: "null")
        if (result.startsWith("acquire-")) f = f.setTiming(id, "queryStartUs", "null").setTiming(id, "queryEndUs", "null")
        return f
    }

    fun removeTimingField(id: String, field: String) =
        copy(timings = timings.map { if (it.id() == q(id)) LinkedHashMap(it).apply { remove(field) } else it })

    fun setSample(i: Int, field: String, raw: String) =
        copy(samples = samples.mapIndexed { j, s -> if (j == i) LinkedHashMap(s).apply { put(field, raw) } else s })

    fun answersFile() = answersText ?: (answers.joinToString("\n") { obj(it) } + "\n")
    fun timingsFile() = timingsText ?: timings.joinToString(",", "[", "]") { obj(it) }
    fun samplesFile() = samplesText
        ?: """{"intervalMs":$intervalMs,"overflow":$overflow,"samples":${samples.joinToString(",", "[", "]") { obj(it) }}}"""
    fun dbFile() = dbText ?: (dbLines.joinToString("\n") + "\n")

    fun writeTo(dir: Path) {
        val files = mapOf(
            "answers.jsonl" to answersFile(), "timings.json" to timingsFile(), "samples.json" to samplesFile(),
            "db-activity.csv" to dbFile(), "settings.json" to settings,
        )
        for ((name, text) in files) if (name !in omit) dir.resolve(name).writeText(text)
        for ((name, bytes) in rawFiles) Files.write(dir.resolve(name), bytes)
    }

    /**
     * 실행 폴더를 만들고 분석기를 돌린다. 앞서 있던 보고를 흉내 내려고 report.json·metrics.tsv에 낡은 내용을 미리 둔다
     * (입력 오류면 지워져야 하고, 0·2면 덮어써야 한다 — 3절·5절).
     */
    fun run(expect: String? = null, expectName: String = "expect.json", extraArgs: List<String> = emptyList()): RunResult {
        val dir = Files.createTempDirectory("run-")
        writeTo(dir)
        dir.resolve("report.json").writeText(STALE_REPORT)
        dir.resolve("metrics.tsv").writeText(STALE_TSV)
        val args = mutableListOf("--run", dir.toString())
        if (expect != null) {
            val e = Files.createTempDirectory("expect-").resolve(expectName)
            e.writeText(expect)
            args += listOf("--expect", e.toString())
        }
        args += extraArgs
        return Analyzer.run(dir, args)
    }
}

const val STALE_REPORT = """{"verdict":"stale"}"""
const val STALE_TSV = "stale\t1\n"

object Analyzer {
    private val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
    private val classpath = System.getProperty("java.class.path")

    /** cwd = 분석기를 부른 곳(상대 경로 `.`·`..`·`--expect` 같은 이름의 폴더를 풀 기준). null이면 테스트 JVM의 곳. */
    fun run(dir: Path?, args: List<String>, cwd: Path? = null): RunResult {
        val out = Files.createTempFile("out-", ".txt")
        val err = Files.createTempFile("err-", ".txt")
        // 한국어 출력이 컨테이너의 로캘 때문에 깨지지 않게 표준 출력·오류의 인코딩만 UTF-8로 둔다.
        val cmd = listOf(java, "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", classpath, "lab.pool.analyzer.MainKt") + args
        val p = ProcessBuilder(cmd).directory(cwd?.toFile()).redirectOutput(out.toFile()).redirectError(err.toFile()).start()
        if (!p.waitFor(120, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            fail("분석기가 120초 안에 끝나지 않았다: $args")
        }
        return RunResult(dir, p.exitValue(), out.readText(Charsets.UTF_8), err.readText(Charsets.UTF_8))
    }
}

val mapper: JsonMapper = JsonMapper.builder().build()

class RunResult(val dir: Path?, val exit: Int, val stdout: String, val stderr: String) {
    private fun where() = "종료 $exit\n--- 표준 오류 ---\n$stderr\n--- 표준 출력(앞 2000자) ---\n${stdout.take(2000)}"

    fun assertExit(expected: Int) = assertEquals(expected, exit, "종료 코드\n${where()}")

    val tsvText: String by lazy {
        val f = dir!!.resolve("metrics.tsv")
        assertTrue(f.exists(), "metrics.tsv가 없다\n${where()}")
        f.readText(Charsets.UTF_8)
    }

    /** metrics.tsv를 이름 → 값 문자열로. 줄마다 `<이름>\t<값>`인지도 본다. */
    val metrics: Map<String, String> by lazy {
        assertTrue(tsvText.endsWith("\n"), "metrics.tsv의 끝 줄바꿈")
        tsvText.removeSuffix("\n").split("\n").associate { line ->
            val parts = line.split("\t")
            assertEquals(2, parts.size, "metrics.tsv의 줄 꼴: '$line'")
            parts[0] to parts[1]
        }
    }

    val report: JsonNode by lazy {
        val f = dir!!.resolve("report.json")
        assertTrue(f.exists(), "report.json이 없다\n${where()}")
        mapper.readTree(f.readText(Charsets.UTF_8))
    }

    fun m(name: String): String? = metrics[name]

    fun assertMetric(name: String, expected: String) =
        assertEquals(expected, metrics[name], "지표 $name\n${where()}")

    fun assertMetrics(vararg pairs: Pair<String, String>) {
        val actual = pairs.associate { it.first to metrics[it.first] }
        assertEquals(pairs.toMap(), actual, where())
    }

    fun differences(): List<String> = report["differences"].items().map { it.asString() }

    /** 3절: 종료 1, 표준 오류에 `입력 오류: ` 줄, 보고 두 파일이 없다(있던 것은 지워졌다). */
    fun assertInputError() {
        // 까닭을 테스트 결과 XML(system-out)에 남긴다 — 입력 오류 테스트가 다른 규칙에 먼저 걸려 통과했는지 사람이 볼 수 있게.
        println("입력 오류 까닭: " + stderr.lines().firstOrNull { it.startsWith("입력 오류: ") })
        assertExit(1)
        assertTrue(stderr.lines().any { it.startsWith("입력 오류: ") }, "표준 오류에 '입력 오류: '로 시작하는 줄이 없다\n${where()}")
        if (dir != null) {
            assertFalse(dir.resolve("report.json").exists(), "입력 오류인데 report.json이 남았다\n${where()}")
            assertFalse(dir.resolve("metrics.tsv").exists(), "입력 오류인데 metrics.tsv가 남았다\n${where()}")
        }
    }
}

/**
 * 기준 기록. 풀 2, 느린 조회 셋(s1·s2가 연결을 받고 s3이 s1의 연결을 기다린다), 빠른 조회 넷
 * (f1 느린 구간 앞, f2 풀이 찬 때, f3 풀에 느린 조회가 쥐지 않은 연결이 있던 때, f4 느린 구간 뒤).
 * 부하의 끝 = max(sentAtMs + elapsedMs) = f4의 699 + 3 = T+702. 풀 표본·DB 표본 모두 T..T+800으로 덮는다.
 * 지표의 손 계산은 BaselineTest의 EXPECTED_TSV 옆에 적는다.
 */
fun baseline(): Fixture = Fixture(
    answers = listOf(
        answer("f1", "fast", T_MS + 4, "7.5"),
        answer("s1", "slow", T_MS + 9, "292.0"),
        answer("s2", "slow", T_MS + 10, "392.0"),
        answer("s3", "slow", T_MS + 12, "591.5"),
        answer("f2", "fast", T_MS + 99, "202.25"),
        answer("f3", "fast", T_MS + 449, "2.0"),
        answer("f4", "fast", T_MS + 699, "3"),
    ),
    timings = listOf(
        //       id    ep      start    acqS     acqE     qS       qE       end
        timing("f1", "fast", 4_000, 5_000, 10_100, 10_100, 11_000, 11_100),
        timing("s1", "slow", 10_000, 10_000, 10_000, 10_000, 300_000, 300_500),
        timing("s2", "slow", 10_000, 10_200, 10_500, 10_500, 400_000, 400_500),
        timing("s3", "slow", 10_000, 10_400, 300_600, 300_600, 600_000, 600_200),
        timing("f2", "fast", 9_000, 100_000, 300_550, 300_550, 301_000, 301_100),
        timing("f3", "fast", 9_000, 450_000, 450_200, 450_200, 451_000, 451_100),
        timing("f4", "fast", 599_000, 700_000, 700_050, 700_050, 700_500, 700_600),
    ),
    samples = listOf(
        sample(T_MS + 0, 0, 2, 0, 2),
        sample(T_MS + 100, 2, 0, 2, 2),
        sample(T_MS + 350, 2, 0, 0, 2),
        sample(T_MS + 500, 1, 1, 1, 2),
        sample(T_MS + 800, 0, 2, 0, 2),
    ),
    dbLines = listOf(DB_HEADER, "${T_MS},0,2,0,2", "${T_MS + 300},2,0,0,2", "${T_MS + 800},1,1,0,3"),
    settings = """{"hikari":{"poolName":"lab","maximumPoolSize":2},"tomcat":{"threads":10}}""",
)

/**
 * 빠른 조회만 있는 기록(느린 조회 없음 — 대조군 꼴). 요청 i는 acquireStart = i×100ms, 연결 대기 waitUs[i],
 * 쿼리 500μs. 표본은 부하 앞뒤를 덮는다.
 */
fun fastOnly(elapsed: List<String>, waitUs: List<Long> = elapsed.map { 100L }, results: List<String>? = null): Fixture {
    val answers = mutableListOf<Fields>()
    val timings = mutableListOf<Fields>()
    for (i in elapsed.indices) {
        val id = "f$i"
        val acqS = (i + 1) * 100_000L
        val acqE = acqS + waitUs[i]
        val result = results?.get(i) ?: "ok"
        val hasQuery = result == "ok" || result == "query-error"
        timings += timing(
            id, "fast", acqS, acqS, acqE,
            if (hasQuery) acqE else null, if (hasQuery) acqE + 500 else null, acqE + 600, result,
        )
        answers += answer(id, "fast", T_MS + (i + 1) * 100L - 1, elapsed[i], status = if (result == "ok") 200 else 503)
    }
    val maxElapsed = elapsed.maxOf { it.toBigDecimal() }.toLong() + 1
    return Fixture(
        answers = answers, timings = timings,
        samples = listOf(sample(T_MS, 0, 2, 0, 2), sample(T_MS + (elapsed.size + 2) * 100L + maxElapsed, 0, 2, 0, 2)),
        dbLines = listOf(DB_HEADER, "$T_MS,0,2,0,2", "${T_MS + (elapsed.size + 2) * 100L + maxElapsed},0,2,0,2"),
        settings = """{"hikari":{"maximumPoolSize":2}}""",
    )
}

/** 느린 조회만 있는 기록. 각 줄 = (id, acqS, acqE, qE, result) — 오프셋 μs. qS = acqE. */
fun slowOnly(vararg rows: SlowRow): Fixture {
    val timings = rows.map { r ->
        val hasQuery = r.result == "ok" || r.result == "query-error"
        timing(r.id, "slow", r.acqS, r.acqS, r.acqE, if (hasQuery) r.qS ?: r.acqE else null, if (hasQuery) r.qE else null,
            maxOf(r.qE, r.acqE) + 100, r.result)
    }
    val answers = rows.map { answer(it.id, "slow", T_MS, "1", status = if (it.result == "ok") 200 else 503) }
    val lastMs = T_MS + rows.maxOf { maxOf(it.qE, it.acqE) } / 1000 + 1000
    return Fixture(
        answers = answers, timings = timings,
        samples = listOf(sample(T_MS, 0, 2, 0, 2), sample(lastMs, 0, 2, 0, 2)),
        dbLines = listOf(DB_HEADER, "$T_MS,0,2,0,2", "$lastMs,0,2,0,2"),
        settings = """{"hikari":{"maximumPoolSize":2}}""",
    )
}

data class SlowRow(val id: String, val acqS: Long, val acqE: Long, val qE: Long, val result: String = "ok", val qS: Long? = null)

/** JSON 배열의 원소들(Jackson 3의 JsonNode에는 Kotlin의 map과 이름이 겹치는 메서드가 있어 목록으로 바꿔 쓴다). */
fun JsonNode.items(): List<JsonNode> = (0 until size()).map { get(it) }
