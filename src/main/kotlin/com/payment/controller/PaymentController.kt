package com.payment.controller

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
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
    private val signatureValidator: WebhookSignatureValidator,
    private val objectMapper: ObjectMapper // 💡 1. JSON 파싱을 위해 Jackson 빈 주입!
) {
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

        // 2. 검증 통과! 데이터 추출
        log.info("✅ 웹훅 시그니처 검증 통과! 데이터 정합성 동기화 시작.")
        
        val webhookData = try {
            // 💡 2. 검증이 끝난 안전한 JSON 문자열을 코틀린 객체로 파싱합니다.
            objectMapper.readValue<WebhookPayload>(payload)
        } catch (e: Exception) {
            log.error("🚨 웹훅 페이로드 파싱 실패: $payload", e)
            return ResponseEntity.badRequest().build()
        }

        // 💡 3. 서비스 계층으로 위임 (트랜잭션 처리를 위해 컨트롤러에서 Repository 직접 호출은 피합니다)
        // paymentService 내부에 paymentRepository.updateStatusWithCondition()을 호출하는 메서드가 있다고 가정합니다.
        try {
            paymentService.syncWebhookStatus(webhookData.orderId, webhookData.status)
            log.info("✅ 웹훅 데이터 동기화 완료: orderId=${webhookData.orderId}, status=${webhookData.status}")
        } catch (e: Exception) {
            log.error("🚨 웹훅 상태 업데이트 중 에러 발생", e)
            // 에러가 나도 PG사에게는 200을 줘서 재시도를 막거나, 500을 줘서 다시 쏘게 만들 수 있습니다.
            // 여기서는 내부 에러 시 재시도를 유도하기 위해 500을 반환합니다.
            return ResponseEntity.internalServerError().build()
        }
        
        return ResponseEntity.ok().build()
    }
}

// 💡 4. PG사가 보내주는 웹훅 JSON을 담을 DTO 추가
data class WebhookPayload(
    val orderId: String,
    val status: String
)

data class PaymentRequest(val userId: Long, val cartId: Long)

data class PaymentResponse(
    val orderId: String,
    val status: String,
    val message: String? = null
)