package com.payment.controller

import com.payment.domain.AuthorizationResult
import com.payment.domain.PaymentService
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/v1/payments")
class PaymentController(
    private val paymentService: PaymentService
) {

    /**
     * [기능 A] 결제 승인 요청 API
     */
    @PostMapping("/authorize")
    suspend fun authorize(
        @RequestBody request: PaymentRequest
    ): ResponseEntity<PaymentResponse> {
        // 💡 서비스 스펙에 맞춰 userId와 cartId만 전달합니다. (orderId는 내부에서 생성)
        val result = paymentService.authorize(
            userId = request.userId,
            cartId = request.cartId
        )

        // 💡 Sealed Interface를 활용한 타입 안전한 응답 분기
        return when (result) {
            is AuthorizationResult.Approved -> 
                ResponseEntity.ok(PaymentResponse(result.orderId, "SUCCESS"))

            is AuthorizationResult.Declined -> 
                ResponseEntity.badRequest().body(PaymentResponse(result.orderId, "FAILED", result.reason))

            is AuthorizationResult.PendingRetry -> 
                // PG 타임아웃 시 202 Accepted를 반환하여 클라이언트에게 "처리 중"임을 알림
                ResponseEntity.status(HttpStatus.ACCEPTED).body(PaymentResponse(result.orderId, "PENDING"))

            is AuthorizationResult.Conflict -> 
                // 이중 결제 시도 시 409 Conflict 반환
                ResponseEntity.status(HttpStatus.CONFLICT).body(PaymentResponse(result.existingOrderId, "CONFLICT", "이미 진행 중인 결제가 있습니다."))
        }
    }

    /**
     * [기능 B] PG사 웹훅 수신 (보안 검증 및 멱등적 업데이트)
     */
    @PostMapping("/webhook")
    suspend fun handleWebhook(
        @RequestHeader("X-PG-Signature") signature: String,
        @RequestBody payload: String
    ): ResponseEntity<Unit> {
        // TODO: Phase 5 후반부에서 HMAC 검증 로직 추가 예정
        return ResponseEntity.ok().build()
    }
}

data class PaymentRequest(val userId: Long, val cartId: Long)

data class PaymentResponse(
    val orderId: String,
    val status: String,
    val message: String? = null
)