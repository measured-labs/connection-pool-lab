package lab.pool

import com.zaxxer.hikari.HikariDataSource
import org.apache.coyote.AbstractProtocol
import org.apache.tomcat.util.threads.VirtualThreadExecutor
import org.postgresql.PGConnection
import org.springframework.boot.tomcat.TomcatWebServer
import org.springframework.boot.web.server.context.WebServerApplicationContext
import org.springframework.context.ApplicationContext
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.lang.management.ManagementFactory
import java.sql.DriverManager
import org.apache.tomcat.util.threads.ThreadPoolExecutor as TomcatThreadPoolExecutor

/**
 * 측정을 흐리는 설정의 떠 있는 값 — 되도록 떠 있는 객체에서 읽는다(HikariDataSource, 빌린 연결, JdbcTemplate,
 * Tomcat의 프로토콜 핸들러, JVM의 GC·메모리 MXBean). 실행 스크립트가 실행마다 받아 `settings.json`으로 남기고 조건과 견준다.
 * 읽지 못한 값은 "읽지 못함: <까닭>". PostgreSQL 서버의 값은 여기서 읽지 않는다 — 실행 스크립트가 pg_settings를 그대로 남긴다.
 *
 * 떠 있는 객체가 아니라 설정 문자열이나 JVM 전역 값에서 읽는 칸(떠 있는 쪽에서 읽을 API가 없거나, 떠 있는 값을 따로 낸다):
 * - `hikari.dataSourceProperties`: Hikari가 드라이버에 넘긴 속성(설정 문자열). 연결에서 읽을 수 있는 것은 `pgjdbc`에 따로 낸다.
 * - `hikari.systemProperties`: JVM 시스템 속성(주지 않았으면 Hikari 기본값이 쓰인다는 표시).
 * - `threads.virtualThreadsProperty`: 설정 문자열. 떠 있는 값은 `tomcat.executorVirtualThreads`와 `threads.requestThreadVirtual`.
 * - `pgjdbc.driverManagerLoginTimeoutSeconds`·`pgjdbc.dataSourceLoginTimeoutSeconds`: 둘 다 JVM 전역 `DriverManager`의 값(연결 하나의
 *   값이 아니다 — Hikari의 `DriverDataSource`가 로그인 타임아웃을 `DriverManager`에 쓰고 읽는다. Hikari가 connectionTimeout에서 계산해 덮어쓴 전역).
 */
@RestController
class SettingsController(
    private val context: ApplicationContext,
    private val environment: Environment,
    private val dataSource: HikariDataSource,
    private val jdbcTemplate: JdbcTemplate,
    private val sampler: PoolSampler,
) {
    @GetMapping("/settings")
    fun settings(): Map<String, Any?> = linkedMapOf(
        "hikari" to read { hikari() },
        "pgjdbc" to read { pgjdbc() },
        "jdbcTemplate" to read {
            linkedMapOf(
                "queryTimeoutSeconds" to jdbcTemplate.queryTimeout,
                "fetchSize" to jdbcTemplate.fetchSize,
                "maxRows" to jdbcTemplate.maxRows,
                // DbCall이 묶는 DataSource와 JdbcTemplate의 DataSource가 같은 객체여야 묶인 연결을 쓴다
                "sameDataSourceAsDbCall" to (jdbcTemplate.dataSource === dataSource),
            )
        },
        "tomcat" to read { tomcat() },
        "threads" to linkedMapOf(
            // 설정 문자열 — 떠 있는 값은 tomcat.executorVirtualThreads와 아래 requestThreadVirtual
            "virtualThreadsProperty" to environment.getProperty("spring.threads.virtual.enabled"),
            // 이 요청(/settings)을 처리하는 스레드 — 업무 요청과 같은 Tomcat 실행기에서 온다
            "requestThreadVirtual" to Thread.currentThread().isVirtual,
        ),
        "sampler" to linkedMapOf("intervalMs" to sampler.intervalMs),
        "runtime" to linkedMapOf(
            "javaVersion" to System.getProperty("java.version"),
            "availableProcessors" to Runtime.getRuntime().availableProcessors(),
            "maxMemoryBytes" to Runtime.getRuntime().maxMemory(), // 힙 상한
            // 떠 있는 GC(GarbageCollectorMXBean의 이름 — G1이면 "G1 Young Generation" 등, Serial이면 "Copy"·"MarkSweepCompact")
            "garbageCollectors" to ManagementFactory.getGarbageCollectorMXBeans().map { it.name },
            // JVM이 받은 옵션(JAVA_TOOL_OPTIONS 포함) — 실행 스크립트가 compose.yaml의 JAVA_TOOL_OPTIONS와 견준다
            "inputArguments" to ManagementFactory.getRuntimeMXBean().inputArguments,
        ),
    )

    private fun hikari(): Map<String, Any?> = linkedMapOf(
        "poolName" to dataSource.poolName,
        "maximumPoolSize" to dataSource.maximumPoolSize,
        "minimumIdle" to dataSource.minimumIdle,
        "connectionTimeoutMs" to dataSource.connectionTimeout,
        "idleTimeoutMs" to dataSource.idleTimeout,
        "maxLifetimeMs" to dataSource.maxLifetime,
        "keepaliveTimeMs" to dataSource.keepaliveTime,
        "validationTimeoutMs" to dataSource.validationTimeout,
        "leakDetectionThresholdMs" to dataSource.leakDetectionThreshold,
        "autoCommit" to dataSource.isAutoCommit,
        // 설정 문자열(드라이버에 넘긴 속성) — 떠 있는 값이 아니다(클래스 주석)
        "dataSourceProperties" to dataSource.dataSourceProperties.entries.associate { it.key.toString() to it.value.toString() }.toSortedMap(),
        // 문서 표에 없는 숨은 동작의 시스템 속성(주지 않았으면 Hikari 기본값 — docs/dependencies.md 2절)
        // JVM 시스템 속성 — 떠 있는 값이 아니다(클래스 주석)
        "systemProperties" to HIKARI_SYSTEM_PROPERTIES.associateWith { System.getProperty(it) ?: "설정 안 됨(Hikari 기본값)" },
        "pool" to dataSource.hikariPoolMXBean?.let {
            linkedMapOf("total" to it.totalConnections, "active" to it.activeConnections, "idle" to it.idleConnections, "awaiting" to it.threadsAwaitingConnection)
        },
    )

    /** 풀에서 연결 하나를 빌려 드라이버가 실제로 쓰는 값을 읽는다. */
    private fun pgjdbc(): Map<String, Any?> = dataSource.connection.use { con ->
        val pg = con.unwrap(PGConnection::class.java)
        linkedMapOf(
            "driverVersion" to con.metaData.driverVersion,
            "serverVersion" to con.metaData.databaseProductVersion,
            "networkTimeoutMs" to con.networkTimeout, // pgjdbc: socketTimeout
            "prepareThreshold" to pg.prepareThreshold,
            "defaultFetchSize" to pg.defaultFetchSize,
            "autosave" to pg.autosave.toString(),
            "autoCommit" to con.autoCommit,
            "transactionIsolation" to con.transactionIsolation,
            // JVM 전역 DriverManager의 값 — 이 연결의 값이 아니다. Hikari가 connectionTimeout에서 계산해 덮어쓴다(docs/dependencies.md 3절)
            "driverManagerLoginTimeoutSeconds" to DriverManager.getLoginTimeout(),
            // 이것도 DriverManager의 전역 값을 돌려준다(HikariDataSource → DriverDataSource.getLoginTimeout)
            "dataSourceLoginTimeoutSeconds" to read { dataSource.loginTimeout },
        )
    }

    private fun tomcat(): Map<String, Any?> {
        val server = (context as? WebServerApplicationContext)?.webServer
            ?: return mapOf("error" to "읽지 못함: 웹 서버 문맥이 아니다")
        if (server !is TomcatWebServer) return mapOf("error" to "읽지 못함: Tomcat이 아니다 (${server.javaClass.name})")
        val protocol = server.tomcat.connector.protocolHandler as? AbstractProtocol<*>
            ?: return mapOf("error" to "읽지 못함: 프로토콜 핸들러 ${server.tomcat.connector.protocolHandler.javaClass.name}")
        val executor = protocol.executor
        return linkedMapOf(
            "protocolHandler" to protocol.javaClass.name,
            "executor" to (executor?.javaClass?.name ?: "읽지 못함: 실행기가 없다"),
            "executorVirtualThreads" to (executor is VirtualThreadExecutor),
            // 플랫폼 스레드 실행기일 때만 뜻이 있다
            "maxThreads" to protocol.maxThreads,
            "minSpareThreads" to protocol.minSpareThreads,
            "maxQueueSize" to protocol.maxQueueSize,
            "executorQueueRemainingCapacity" to (executor as? TomcatThreadPoolExecutor)?.queue?.remainingCapacity(),
            "acceptCount" to protocol.acceptCount,
            "maxConnections" to protocol.maxConnections,
            "connectionTimeoutMs" to protocol.connectionTimeout,
            "keepAliveTimeoutMs" to protocol.keepAliveTimeout,
        )
    }

    private fun read(block: () -> Any?): Any? = try {
        block()
    } catch (e: Exception) {
        "읽지 못함: ${e.javaClass.simpleName}: ${e.message}"
    }

    private companion object {
        val HIKARI_SYSTEM_PROPERTIES = listOf(
            "com.zaxxer.hikari.aliveBypassWindowMs",
            "com.zaxxer.hikari.housekeeping.periodMs",
            "com.zaxxer.hikari.timeoutMs.floor",
        )
    }
}
