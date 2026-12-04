package lab.pool.analyzer

import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

// 분석기: analyzer --run <실행 폴더> [--expect <기대 파일>]
// 종료 코드: 0 일치 · 1 입력 오류 또는 분석기 자신의 오류(출력 파일을 쓰지 않고, 있던 것은 지운다) · 2 기대와 다름. 규칙: docs/measurement.md 3~5절.

data class Range(val min: Double?, val max: Double?)

/**
 * 인자에서 `--run` 바로 뒤의 값마다 그 폴더 — 인자 오류여도 있던 보고를 지울 곳(docs/measurement.md 3절).
 * `--`로 시작하는 값은 폴더가 아니라 빠진 값(다음 인자의 이름)이라 뺀다.
 */
private fun runDirsIn(args: Array<String>): List<Path> =
    args.indices.filter { args[it] == "--run" && it + 1 < args.size && !args[it + 1].startsWith("--") }
        .mapNotNull { runCatching { Path.of(args[it + 1]) }.getOrNull() }

private fun path(value: String): Path = try { Path.of(value) } catch (e: java.nio.file.InvalidPathException) { throw InputError("경로가 아니다: $value") }

private fun parseArgs(args: Array<String>): Pair<Path, Path?> {
    var run: Path? = null
    var expect: Path? = null
    var i = 0
    while (i < args.size) {
        val name = args[i]
        val value = args.getOrNull(i + 1) ?: throw InputError("$name 뒤에 값이 없다")
        when (name) {
            "--run" -> { if (run != null) throw InputError("--run 이 두 번 나온다"); run = path(value) }
            "--expect" -> { if (expect != null) throw InputError("--expect 가 두 번 나온다"); expect = path(value) }
            else -> throw InputError("모르는 인자 '$name' (쓰는 법: --run <실행 폴더> [--expect <기대 파일>])")
        }
        i += 2
    }
    return (run ?: throw InputError("--run 이 없다")) to expect
}

fun readExpect(file: Path, known: Set<String>): Map<String, Range> {
    if (!Files.isRegularFile(file)) throw InputError("기대 파일 $file 이 없다")
    val text = readUtf8(file, "기대 파일")
    val root = try { mapper.readTree(text) } catch (e: Exception) { throw InputError("기대 파일: JSON이 아니다") }
    if (!root.isObject || root.size() == 0) throw InputError("기대 파일: 비지 않은 JSON 객체여야 한다")
    val out = linkedMapOf<String, Range>()
    for ((name, v) in root.properties()) {
        if (name !in known) throw InputError("기대 파일: 모르는 지표 '$name'")
        if (!v.isObject || v.size() == 0 || v.properties().any { it.key != "min" && it.key != "max" }) {
            throw InputError("기대 파일 $name: {\"min\": 수, \"max\": 수} 가운데 하나 이상만 있는 객체여야 한다")
        }
        fun bound(k: String): Double? = v.get(k)?.let { if (!it.isNumber) throw InputError("기대 파일 $name.$k: 수가 아니다"); it.asDouble() }
        val r = Range(bound("min"), bound("max"))
        if (r.min != null && r.max != null && r.min > r.max) throw InputError("기대 파일 $name: min > max")
        out[name] = r
    }
    return out
}

fun format(v: Double?): String = v?.let { BigDecimal.valueOf(it).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() } ?: "null"

/** 기대의 경계는 반올림하지 않고 적힌 수 그대로(끝의 0과 소수점만 지운다) — 경계 0.9915가 0.992로 보이지 않게. */
private fun bound(v: Double?): String = v?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() } ?: "null"

private fun judge(metrics: Map<String, Double?>, expect: Map<String, Range>): List<String> {
    val diffs = ArrayList<String>()
    for (name in ALWAYS_ZERO) {
        val v = metrics[name]
        if (v != 0.0) diffs += "$name: ${format(v)} — 늘 0이어야 한다"
    }
    for ((name, r) in expect) {
        val v = metrics[name]
        when {
            v == null -> diffs += "$name: 값 없음 — 기대 [${bound(r.min)}, ${bound(r.max)}]"
            (r.min != null && v < r.min) || (r.max != null && v > r.max) -> diffs += "$name: ${format(v)} — 기대 [${bound(r.min)}, ${bound(r.max)}] 밖"
        }
    }
    return diffs
}

fun main(args: Array<String>) {
    fun fail(line: String): Nothing {
        runDirsIn(args).forEach { dir -> listOf("report.json", "metrics.tsv").forEach { runCatching { Files.deleteIfExists(dir.resolve(it)) } } }
        System.err.println(line)
        exitProcess(1)
    }
    try {
        val (run, expectFile) = parseArgs(args)
        val report = computeMetrics(readRun(run))
        val expect = expectFile?.let { readExpect(it, report.metrics.keys) } ?: emptyMap()
        val diffs = judge(report.metrics, expect)
        val json = linkedMapOf(
            "verdict" to if (diffs.isEmpty()) "pass" else "fail",
            "expect" to expectFile?.fileName?.toString(),
            "differences" to diffs,
            "metrics" to report.metrics.mapValues { (_, v) -> v?.let { BigDecimal(format(it)) } },
            "slowWaitMatches" to report.slowWaitMatches,
        )
        Files.writeString(run.resolve("report.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(json) + "\n")
        Files.writeString(run.resolve("metrics.tsv"), report.metrics.entries.sortedBy { it.key }.joinToString("") { "${it.key}\t${format(it.value)}\n" })
        for ((k, v) in report.metrics) println("$k\t${format(v)}")
        report.slowWaitMatches.forEach {
            println("slowWaitMatch\t${it.requestId}\twait=${format(it.waitMs)}ms\treleasedBy=${it.releasedByRequestId}\tquery=${format(it.releasedByQueryMs)}ms\tgap=${format(it.gapMs)}ms\tdurationDiff=${format(it.durationDiffMs)}ms")
        }
        if (diffs.isEmpty()) {
            println("판정: 일치" + (expectFile?.let { " (기대 파일 ${it.fileName})" } ?: " (기대 파일 없음 — 늘 0인 지표만 견줌)"))
            exitProcess(0)
        }
        println("판정: 기대와 다름")
        diffs.forEach { println("  - $it") }
        exitProcess(2)
    } catch (e: InputError) {
        fail("입력 오류: ${e.message}")
    } catch (e: Exception) {
        fail("분석기 오류: ${e.javaClass.name}: ${e.message}")
    }
}
