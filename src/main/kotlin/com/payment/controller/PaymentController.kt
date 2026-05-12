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
        // 💡 PG사가 암호화해서 보내주는 헤더
        @RequestHeader("X-PG-Signature") signature: String,
        // 💡 RequestBody를 객체가 아닌 String(날것의 JSON)으로 받아야 암호화가 안 깨집니다!
        @RequestBody payload: String 
    ): ResponseEntity<Unit> {
        
        log.info("웹훅 수신됨 - 서명: $signature")

        // 1. 철통 보안: Signature 검증
        if (!signatureValidator.isValid(payload, signature)) {
            // 검증 실패 시 해커에게 힌트를 주지 않기 위해 단순 401을 뱉고 통신을 끊습니다.
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        }

        // 2. 검증 통과! 이제 안전하게 비즈니스 로직을 처리합니다.
        log.info("✅ 웹훅 시그니처 검증 통과! 데이터 정합성 동기화 시작.")
        
        // TODO: payload(JSON)를 파싱하여 orderId와 status를 추출한 뒤,
        // paymentRepository.updateStatusWithCondition()을 호출해 상태를 멱등적으로 업데이트합니다.
        
        return ResponseEntity.ok().build() // PG사에게 "잘 받았음!" 200 OK 응답
    }
}

data class PaymentRequest(val userId: Long, val cartId: Long)

data class PaymentResponse(
    val orderId: String,
    val status: String,
    val message: String? = null
)