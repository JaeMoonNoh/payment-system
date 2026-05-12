package com.payment.controller

import com.payment.domain.AuthorizationResult
import com.payment.domain.PaymentService
import com.payment.util.WebhookSignatureValidator
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/v1/payments")
class PaymentController(
    private val paymentService: PaymentService,
    // 💡 에러 원인 1: 이 부분이 누락되어서 'signatureValidator'를 못 찾았습니다!
    private val signatureValidator: WebhookSignatureValidator 
) {
    // 💡 에러 원인 2: 이 부분이 누락되어서 'log'를 못 찾았습니다!
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * [기능 A] 결제 승인 요청 API
     */
    @PostMapping("/authorize")
    suspend fun authorize(
        @RequestBody request: PaymentRequest
    ): ResponseEntity<PaymentResponse> {
        val result = paymentService.authorize(
            userId = request.userId,
            cartId = request.cartId
        )

        return when (result) {
            is AuthorizationResult.Approved -> 
                ResponseEntity.ok(PaymentResponse(result.orderId, "SUCCESS"))

            is AuthorizationResult.Declined -> 
                ResponseEntity.badRequest().body(PaymentResponse(result.orderId, "FAILED", result.reason))

            is AuthorizationResult.PendingRetry -> 
                ResponseEntity.status(HttpStatus.ACCEPTED).body(PaymentResponse(result.orderId, "PENDING"))

            is AuthorizationResult.Conflict -> 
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
        
        log.info("웹훅 수신됨 - 서명: $signature")

        // 1. 철통 보안: Signature 검증
        if (!signatureValidator.isValid(payload, signature)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        }

        // 2. 검증 통과
        log.info("✅ 웹훅 시그니처 검증 통과! 데이터 정합성 동기화 시작.")
        
        // TODO: payload 파싱 및 paymentRepository.updateStatusWithCondition() 위임 로직
        
        return ResponseEntity.ok().build()
    }
}

data class PaymentRequest(val userId: Long, val cartId: Long)

data class PaymentResponse(
    val orderId: String,
    val status: String,
    val message: String? = null
)