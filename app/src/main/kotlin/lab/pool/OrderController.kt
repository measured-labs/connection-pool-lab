package lab.pool

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 연결 풀 하나를 함께 쓰는 두 끝점(쿼리와 행 수: ADR-000 2절).
 * - 빠른 조회 `GET /orders/{id}`: 기본키로 한 행.
 * - 느린 조회 `GET /orders/count-by-email?email=`: 대소문자를 무시한 이메일로 주문 수 — `lower(customer_email)`에 인덱스가 없어 전체를 훑는다.
 * 둘 다 `X-Request-Id`(부하 도구가 만든 id)가 없거나 비면 400이고 시각 기록을 남기지 않는다.
 */
@RestController
class OrderController(private val db: DbCall, private val runClock: RunClock) {

    @GetMapping("/orders/{id}")
    fun fast(@RequestHeader("X-Request-Id", required = false) requestId: String?, @PathVariable id: Long): ResponseEntity<Any> {
        val clock = runClock.startRequest()
        if (requestId.isNullOrBlank()) return ResponseEntity.badRequest().body(mapOf("error" to "X-Request-Id가 없다"))
        val outcome = db.run(requestId, "fast", clock) { jdbc ->
            jdbc.sql("select id, customer_id, customer_email, amount, status, created_at::text as created_at from orders where id = :id")
                .param("id", id)
                .query()
                .listOfRows()
                .firstOrNull()
        }
        if (outcome.result != DbResult.OK) return failure(requestId, outcome.result)
        val row = outcome.value ?: return ResponseEntity.status(404).body(mapOf("requestId" to requestId, "result" to "not-found"))
        return ResponseEntity.ok(row)
    }

    @GetMapping("/orders/count-by-email")
    fun slow(@RequestHeader("X-Request-Id", required = false) requestId: String?, @RequestParam email: String): ResponseEntity<Any> {
        val clock = runClock.startRequest()
        if (requestId.isNullOrBlank()) return ResponseEntity.badRequest().body(mapOf("error" to "X-Request-Id가 없다"))
        val outcome = db.run(requestId, "slow", clock) { jdbc ->
            jdbc.sql("select count(*) from orders where lower(customer_email) = lower(:email)")
                .param("email", email)
                .query(Long::class.java)
                .single()
        }
        if (outcome.result != DbResult.OK) return failure(requestId, outcome.result)
        return ResponseEntity.ok(mapOf("email" to email, "orders" to outcome.value))
    }

    private fun failure(requestId: String, result: DbResult): ResponseEntity<Any> =
        ResponseEntity.status(result.httpStatus).body(mapOf("requestId" to requestId, "result" to result.label))
}
