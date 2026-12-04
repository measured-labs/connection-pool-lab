package lab.pool.analyzer

import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

// 실행 폴더의 입력 다섯을 읽고 꼴을 검사한다. 꼴이 틀리면 InputError(종료 코드 1). 규칙: docs/measurement.md 3절.

class InputError(message: String) : Exception(message)

val ENDPOINTS = listOf("fast", "slow")
val RESULTS = listOf("ok", "acquire-timeout", "acquire-error", "query-error")
private val NO_CONNECTION_RESULTS = setOf("acquire-timeout", "acquire-error")
const val DB_ACTIVITY_HEADER = "at_ms,active,idle,idle_in_transaction,total"

data class Answer(val requestId: String, val endpoint: String, val sentAtMs: Long, val status: Int, val elapsedMs: Double, val errorCode: Long)

data class Timing(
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
) {
    val waitMs: Double get() = (acquireEndUs - acquireStartUs) / 1000.0
    val queryMs: Double? get() = if (queryStartUs != null && queryEndUs != null) (queryEndUs - queryStartUs) / 1000.0 else null
}

data class PoolSample(val atMs: Long, val active: Long, val idle: Long, val awaiting: Long, val total: Long)

data class DbSample(val atMs: Long, val active: Long, val idle: Long, val idleInTransaction: Long, val total: Long)

data class RunInputs(
    val answers: List<Answer>,
    val timings: List<Timing>,
    val sampleIntervalMs: Long,
    val samples: List<PoolSample>,
    val dbSamples: List<DbSample>,
    val maximumPoolSize: Long,
)

val mapper: JsonMapper = JsonMapper.builder().build()

private fun readText(dir: Path, name: String): String {
    val f = dir.resolve(name)
    if (!Files.isRegularFile(f)) throw InputError("$name 이 없다")
    val text = readUtf8(f, name)
    if (text.isBlank()) throw InputError("$name 이 비었다")
    return text
}

/** 파일을 UTF-8로 읽는다. 읽지 못하면(권한, UTF-8이 아닌 바이트 등) 입력 오류. */
fun readUtf8(f: Path, where: String): String = try {
    Files.readString(f)
} catch (e: IOException) {
    throw InputError("$where 를 읽지 못했다(${e.javaClass.simpleName}: ${e.message})")
}

private fun parse(text: String, where: String): JsonNode = try {
    mapper.readTree(text)
} catch (e: JacksonException) {
    throw InputError("$where: JSON이 아니다(${e.originalMessage})")
}

private fun JsonNode.str(field: String, where: String): String {
    val n = get(field)
    if (n == null || !n.isString || n.asString().isBlank()) throw InputError("$where: $field 는 비지 않은 문자열이어야 한다")
    return n.asString()
}

/** 칸이 없거나 null이면 null, 있으면 비지 않은 문자열이어야 한다. */
private fun JsonNode.strOrNull(field: String, where: String): String? {
    val n = get(field)
    if (n == null || n.isNull) return null
    return str(field, where)
}

private fun JsonNode.long(field: String, where: String, min: Long = 0): Long {
    val n = get(field)
    if (n == null || !n.isIntegralNumber || !n.canConvertToLong()) throw InputError("$where: $field 는 정수여야 한다")
    val v = n.asLong()
    if (v < min) throw InputError("$where: $field 는 $min 이상이어야 한다($v)")
    return v
}

private fun JsonNode.longOrNull(field: String, where: String): Long? {
    val n = get(field)
    if (n == null || n.isNull) return null
    return long(field, where)
}

private fun JsonNode.number(field: String, where: String): Double {
    val n = get(field)
    if (n == null || !n.isNumber) throw InputError("$where: $field 는 수여야 한다")
    val v = n.asDouble()
    if (v.isNaN() || v < 0) throw InputError("$where: $field 는 0 이상이어야 한다($v)")
    return v
}

fun readAnswers(dir: Path): List<Answer> {
    val lines = readText(dir, "answers.jsonl").lines()
    val answers = ArrayList<Answer>()
    val seen = HashSet<String>()
    lines.forEachIndexed { i, line ->
        if (line.isBlank()) return@forEachIndexed
        val where = "answers.jsonl ${i + 1}행"
        val n = parse(line, where)
        if (!n.isObject) throw InputError("$where: JSON 객체가 아니다")
        if (n.str("type", where) != "answer") throw InputError("$where: type 은 \"answer\" 여야 한다")
        val a = Answer(
            requestId = n.str("requestId", where),
            endpoint = n.str("endpoint", where).also { if (it !in ENDPOINTS) throw InputError("$where: endpoint '$it' 는 $ENDPOINTS 가운데 하나여야 한다") },
            sentAtMs = n.long("sentAtMs", where),
            status = n.long("status", where).also { if (it > 999) throw InputError("$where: status 가 HTTP 상태가 아니다($it)") }.toInt(),
            elapsedMs = n.number("elapsedMs", where),
            errorCode = n.long("errorCode", where),
        )
        if (!seen.add(a.requestId)) throw InputError("$where: requestId '${a.requestId}' 가 두 번 나온다")
        answers += a
    }
    if (answers.isEmpty()) throw InputError("answers.jsonl 에 정답 줄이 없다")
    return answers
}

fun readTimings(dir: Path): List<Timing> {
    val root = parse(readText(dir, "timings.json"), "timings.json")
    if (!root.isArray) throw InputError("timings.json: JSON 배열이 아니다")
    val seen = HashSet<String>()
    return root.mapIndexed { i, n ->
        val where = "timings.json [$i]"
        if (!n.isObject) throw InputError("$where: JSON 객체가 아니다")
        val t = Timing(
            requestId = n.str("requestId", where),
            endpoint = n.str("endpoint", where).also { if (it !in ENDPOINTS) throw InputError("$where: endpoint '$it' 는 $ENDPOINTS 가운데 하나여야 한다") },
            startUs = n.long("startUs", where),
            acquireStartUs = n.long("acquireStartUs", where),
            acquireEndUs = n.long("acquireEndUs", where),
            queryStartUs = n.longOrNull("queryStartUs", where),
            queryEndUs = n.longOrNull("queryEndUs", where),
            endUs = n.long("endUs", where),
            result = n.str("result", where).also { if (it !in RESULTS) throw InputError("$where: result '$it' 는 $RESULTS 가운데 하나여야 한다") },
            errorClass = n.strOrNull("errorClass", where),
            sqlState = n.strOrNull("sqlState", where),
        )
        if (t.result == "ok") {
            if (t.errorClass != null || t.sqlState != null) throw InputError("$where: result 가 ok 인데 errorClass·sqlState 가 null 이 아니다")
        } else if (t.errorClass == null) {
            throw InputError("$where: result 가 ${t.result} 인데 errorClass 가 없다")
        }
        if (t.result in NO_CONNECTION_RESULTS) {
            if (t.queryStartUs != null || t.queryEndUs != null) throw InputError("$where: result 가 ${t.result} 인데 queryStartUs·queryEndUs 가 null 이 아니다")
        } else if (t.queryStartUs == null || t.queryEndUs == null) {
            throw InputError("$where: result 가 ${t.result} 인데 queryStartUs·queryEndUs 가운데 null 이 있다")
        }
        val order = listOfNotNull(t.startUs, t.acquireStartUs, t.acquireEndUs, t.queryStartUs, t.queryEndUs, t.endUs)
        if (order.zipWithNext().any { (a, b) -> a > b }) {
            throw InputError("$where: 시각의 차례가 startUs ≤ acquireStartUs ≤ acquireEndUs ≤ queryStartUs ≤ queryEndUs ≤ endUs 가 아니다")
        }
        if (!seen.add(t.requestId)) throw InputError("$where: requestId '${t.requestId}' 가 두 번 나온다")
        t
    }
}

fun readSamples(dir: Path): Pair<Long, List<PoolSample>> {
    val root = parse(readText(dir, "samples.json"), "samples.json")
    if (!root.isObject) throw InputError("samples.json: JSON 객체가 아니다")
    val interval = root.long("intervalMs", "samples.json", min = 1)
    val overflow = root.get("overflow")
    if (overflow == null || !overflow.isBoolean) throw InputError("samples.json: overflow 는 true|false 여야 한다")
    if (overflow.asBoolean()) throw InputError("samples.json: overflow 가 true 다(앱이 표본의 상한을 넘겨 더 쌓지 않았다)")
    val arr = root.get("samples")
    if (arr == null || !arr.isArray) throw InputError("samples.json: samples 는 배열이어야 한다")
    if (arr.size() == 0) throw InputError("samples.json: samples 가 비었다")
    val samples = arr.mapIndexed { i, n ->
        val where = "samples.json samples[$i]"
        if (!n.isObject) throw InputError("$where: JSON 객체가 아니다")
        PoolSample(n.long("atMs", where), n.long("active", where), n.long("idle", where), n.long("awaiting", where), n.long("total", where))
    }
    samples.zipWithNext().forEachIndexed { i, (a, b) ->
        if (b.atMs < a.atMs) throw InputError("samples.json samples[${i + 1}]: atMs 가 앞 표본보다 이르다")
    }
    return interval to samples
}

fun readDbActivity(dir: Path): List<DbSample> {
    val lines = readText(dir, "db-activity.csv").lines().filter { it.isNotBlank() }
    if (lines.first() != DB_ACTIVITY_HEADER) throw InputError("db-activity.csv: 머리 줄이 '$DB_ACTIVITY_HEADER' 가 아니다")
    if (lines.size < 2) throw InputError("db-activity.csv: 표본이 없다")
    val rows = lines.drop(1).mapIndexed { i, line ->
        val cells = line.split(',')
        val v = cells.map { it.toLongOrNull() }
        if (cells.size != 5 || v.any { it == null || it < 0 }) throw InputError("db-activity.csv ${i + 2}행: 0 이상의 정수 다섯 칸이 아니다: $line")
        DbSample(v[0]!!, v[1]!!, v[2]!!, v[3]!!, v[4]!!)
    }
    rows.zipWithNext().forEachIndexed { i, (a, b) ->
        if (b.atMs < a.atMs) throw InputError("db-activity.csv ${i + 3}행: at_ms 가 앞 줄보다 이르다")
    }
    return rows
}

fun readPoolSize(dir: Path): Long {
    val root = parse(readText(dir, "settings.json"), "settings.json")
    val hikari = root.get("hikari")
    if (!root.isObject || hikari == null || !hikari.isObject) throw InputError("settings.json: hikari 객체가 없다")
    return hikari.long("maximumPoolSize", "settings.json hikari", min = 1)
}

fun readRun(dir: Path): RunInputs {
    if (!Files.isDirectory(dir)) throw InputError("실행 폴더 $dir 가 없다")
    val answers = readAnswers(dir)
    val timings = readTimings(dir)
    val (interval, samples) = readSamples(dir)
    // 풀 표본이 부하 구간을 덮어야 한다: 첫 표본 ≤ 첫 요청을 보낸 때, 마지막 표본 ≥ 마지막 응답을 받은 때
    val firstSent = answers.minOf { it.sentAtMs }
    val lastDone = answers.maxOf { it.sentAtMs + it.elapsedMs }
    if (samples.first().atMs > firstSent) throw InputError("samples.json: 첫 표본(${samples.first().atMs})이 첫 요청을 보낸 때($firstSent)보다 늦다")
    if (samples.last().atMs < lastDone) throw InputError("samples.json: 마지막 표본(${samples.last().atMs})이 마지막 응답을 받은 때($lastDone)보다 이르다")
    val dbSamples = readDbActivity(dir)
    // DB 표본도 같은 규칙으로 부하 구간을 덮어야 한다
    if (dbSamples.first().atMs > firstSent) throw InputError("db-activity.csv: 첫 표본(${dbSamples.first().atMs})이 첫 요청을 보낸 때($firstSent)보다 늦다")
    if (dbSamples.last().atMs < lastDone) throw InputError("db-activity.csv: 마지막 표본(${dbSamples.last().atMs})이 마지막 응답을 받은 때($lastDone)보다 이르다")
    return RunInputs(answers, timings, interval, samples, dbSamples, readPoolSize(dir))
}
